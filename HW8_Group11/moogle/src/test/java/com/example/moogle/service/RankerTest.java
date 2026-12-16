package com.example.moogle.service;

import com.example.moogle.SearchSettings;
import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.Keyword;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.QueryPlan;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SearchResult;
import com.example.moogle.model.SiteScore;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RankerTest {
    private final TavilySearchService search = mock(TavilySearchService.class);
    private final KeywordService keywords = mock(KeywordService.class);
    private final WebCrawler crawler = mock(WebCrawler.class);
    private final TagService tagService = mock(TagService.class);
    private final SiteRanker siteRanker = mock(SiteRanker.class);
    private final Ranker ranker = new Ranker(search, keywords, crawler, siteRanker, tagService,
            new SearchSettings(30000, new SearchSettings.Crawl(3, 8, 32), new SearchSettings.Cache(100, 600)),
            new SearchHistoryService());

    @Test
    void ranksV12WithExpandedQueryAndPreservesTheCrawlBatchForCachePolicy() {
        var plan = new QueryPlan("Queen", "Queen music band");
        long deadline = 123L;
        var candidate = candidate("queen", 1);
        var candidates = List.of(candidate);
        var batch = new CrawlBatch(List.of(new CrawlResult(null, true)), true, true);
        when(search.searchCandidates(plan.searchQuery(), deadline)).thenReturn(candidates);
        when(crawler.crawlCandidates(candidates, deadline)).thenReturn(batch);
        when(tagService.getRankedTags(candidate.url(), false, true, List.of())).thenReturn(List.of("Music"));

        var result = ranker.rankV12(plan, deadline, page -> {
            throw new AssertionError("Missing root should not be scored");
        }, item -> Optional.of(new PageRelevance(null, 0.5, 0, 40, true, true)));

        assertThat(result.crawlBatch()).isSameAs(batch);
        assertThat(result.results()).singleElement().satisfies(row -> {
            assertThat(row.rankSource()).isEqualTo("SUMMARY");
            assertThat(row.rankScore()).isEqualTo(30.0);
            assertThat(row.candidate().tags()).containsExactly("Music");
            assertThat(row.candidate().siteScore()).isNull();
        });
        verifyNoInteractions(keywords, siteRanker);
    }

    @Test
    void skipsV12CrawlingForEmptySearchAndPropagatesUpstreamErrors() {
        var empty = new QueryPlan("empty", "empty");
        var failure = new QueryPlan("failure", "failure");
        when(search.searchCandidates(empty.searchQuery(), 123L)).thenReturn(List.of());
        when(search.searchCandidates(failure.searchQuery(), 123L)).thenThrow(
                new TavilySearchService.SearchFailure(HttpStatus.GATEWAY_TIMEOUT));

        var result = ranker.rankV12(empty, 123L, page -> null, item -> Optional.empty());
        assertThat(result.results()).isEmpty();
        assertThat(result.crawlBatch()).isEqualTo(new CrawlBatch(List.of(), false, false));
        assertThatThrownBy(() -> ranker.rankV12(failure, 123L, page -> null, item -> Optional.empty()))
                .isInstanceOfSatisfying(Ranker.UpstreamFailure.class,
                        error -> assertThat(error.status()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT));
        verifyNoInteractions(crawler, tagService, siteRanker);
    }

    @Test
    void ranksScoredCandidatesBeforeMissingRootsAndFailures() {
        var terms = List.of(new Keyword("song", "core", 5));
        when(keywords.getKeywords("song")).thenReturn(terms);
        SearchCandidate fallback = candidate("b", 1);
        SearchCandidate partial = candidate("a", 2);
        SearchCandidate tied = candidate("c", 1);
        SearchCandidate last = candidate("d", 3);
        SearchCandidate crawlFailure = candidate("e", 2);
        SearchCandidate scoreFailure = candidate("f", 3);
        when(search.searchCandidates("song")).thenReturn(List.of(last, tied, fallback, partial, crawlFailure, scoreFailure));

        when(crawler.crawl(eq(fallback.url()), anyLong())).thenReturn(new CrawlResult(null, true));
        when(crawler.crawl(eq(crawlFailure.url()), anyLong())).thenThrow(new IllegalStateException());
        var failedPage = new WebPage(scoreFailure.url(), "", "", List.of());
        when(crawler.crawl(eq(scoreFailure.url()), anyLong()))
                .thenReturn(new CrawlResult(new WebNode(failedPage, List.of()), false));
        when(siteRanker.scoreTree(new WebNode(failedPage, List.of()), terms)).thenThrow(new IllegalStateException());
        when(tagService.getTags(fallback.url(), false, true, List.of())).thenReturn(List.of("歌詞網站"));
        actualPage(partial, terms, 20.0, 24.0, true);
        actualPage(tied, terms, 14.0, 16.0, false);
        actualPage(last, terms, -3.0, -3.0, false);

        assertThat(ranker.rank("song")).containsExactly(
                expected(partial, 20, 24, true),
                expected(tied, 14, 16, false),
                expected(last, -3, -3, false),
                new SearchResult(fallback.title(), fallback.url(), fallback.description(), fallback.originalRank(),
                        null, null, true, false, List.of("歌詞網站"), List.of()),
                unscored(crawlFailure, true),
                unscored(scoreFailure, false));

        var deadline = ArgumentCaptor.forClass(Long.class);
        verify(crawler).crawl(eq(last.url()), deadline.capture());
        verify(crawler).crawl(fallback.url(), deadline.getValue());
        verify(crawler).crawl(partial.url(), deadline.getValue());
        verify(crawler).crawl(tied.url(), deadline.getValue());
    }

    @Test
    void usesOnlyTheCurrentQueryKeywords() {
        SearchCandidate candidate = candidate("a", 1);
        for (String query : List.of("first", "second")) {
            when(search.searchCandidates(query)).thenReturn(List.of(candidate));
        }
        var first = List.of(new Keyword("first", "core", 5));
        var second = List.of(new Keyword("second", "core", 5));
        when(keywords.getKeywords("first")).thenReturn(first);
        when(keywords.getKeywords("second")).thenReturn(second);
        var root = new WebNode(new WebPage(candidate.url(), "", "", List.of()), List.of());
        when(crawler.crawl(eq(candidate.url()), anyLong())).thenReturn(new CrawlResult(root, true));
        when(siteRanker.scoreTree(any(), eq(first))).thenReturn(new SiteScore(10, 10, List.of()));
        when(siteRanker.scoreTree(any(), eq(second))).thenReturn(new SiteScore(20, 20, List.of()));

        assertThat(ranker.rank("first").get(0).siteScore()).isEqualTo(10);
        assertThat(ranker.rank("second").get(0).siteScore()).isEqualTo(20);
    }

    @Test
    void distinguishesEmptyResultsFromUpstreamErrors() {
        when(search.searchCandidates("none")).thenReturn(List.of());
        var failure = new IllegalStateException();
        when(search.searchCandidates("failure")).thenThrow(failure);

        assertThat(ranker.rank("none")).isEmpty();
        assertThatThrownBy(() -> ranker.rank("failure"))
                .isInstanceOf(Ranker.UpstreamFailure.class).hasCause(failure);
        verifyNoInteractions(keywords, crawler, siteRanker, tagService);
    }

    @Test
    void preservesTheTypedStatusReportedByTavily() {
        for (HttpStatus status : List.of(HttpStatus.BAD_GATEWAY, HttpStatus.GATEWAY_TIMEOUT,
                HttpStatus.SERVICE_UNAVAILABLE)) {
            when(search.searchCandidates(status.name())).thenThrow(new TavilySearchService.SearchFailure(status));
            assertThatThrownBy(() -> ranker.rank(status.name()))
                    .isInstanceOfSatisfying(Ranker.UpstreamFailure.class,
                            failure -> assertThat(failure.status()).isEqualTo(status));
        }
    }

    private void actualPage(SearchCandidate candidate, List<Keyword> terms, double pageScore,
                            double siteScore, boolean partial) {
        var page = new WebPage(candidate.url(), "Actual title", "Actual body", List.of());
        var root = new WebNode(page, List.of());
        when(crawler.crawl(eq(candidate.url()), anyLong())).thenReturn(new CrawlResult(root, partial));
        when(siteRanker.scoreTree(root, terms)).thenReturn(new SiteScore(pageScore, siteScore, List.of()));
    }

    private static SearchCandidate candidate(String host, int rank) {
        return new SearchCandidate("Same title", "https://" + host + ".example/song", "Summary", rank);
    }

    private static SearchResult unscored(SearchCandidate candidate, boolean partial) {
        return new SearchResult(candidate.title(), candidate.url(), candidate.description(),
                candidate.originalRank(), null, null, partial, false, List.of(), List.of());
    }

    private static SearchResult expected(SearchCandidate candidate, double pageScore, double siteScore,
                                         boolean partial) {
        return new SearchResult(candidate.title(), candidate.url(), candidate.description(),
                candidate.originalRank(), pageScore, siteScore, partial);
    }
}
