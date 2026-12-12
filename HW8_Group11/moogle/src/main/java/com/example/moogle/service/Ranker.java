package com.example.moogle.service;

import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.Keyword;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SearchResult;
import com.example.moogle.model.WebNode;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.http.HttpStatus;

public class Ranker {

    private static final Comparator<SearchResult> RESULT_ORDER = Comparator
            .comparing(SearchResult::scored).reversed()
            .thenComparing(Comparator.comparingDouble(Ranker::sortableScore).reversed())
            .thenComparingInt(SearchResult::originalRank)
            .thenComparing(SearchResult::url);

    private final TavilySearchService search;
    private final KeywordService keywords;
    private final WebCrawler crawler;
    private final PageRanker pageRanker;
    private final SiteRanker siteRanker;

    public Ranker(TavilySearchService search, KeywordService keywords, WebCrawler crawler,
                  PageRanker pageRanker, SiteRanker siteRanker) {
        this.search = search;
        this.keywords = keywords;
        this.crawler = crawler;
        this.pageRanker = pageRanker;
        this.siteRanker = siteRanker;
    }

    public List<SearchResult> rank(String query) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        List<SearchCandidate> candidates;
        try {
            candidates = search.searchCandidates(query);
        } catch (RuntimeException exception) {
            throw new UpstreamFailure(exception);
        }
        if (candidates.isEmpty()) {
            return List.of();
        }

        List<Keyword> queryKeywords = keywords.getKeywords(query);
        return candidates.stream()
                .map(candidate -> score(candidate, queryKeywords, deadline))
                .sorted(RESULT_ORDER)
                .toList();
    }

    private SearchResult score(SearchCandidate candidate, List<Keyword> queryKeywords, long deadline) {
        CrawlResult crawl;
        try {
            crawl = crawler.crawl(candidate.url(), deadline);
        } catch (RuntimeException failure) {
            return unscored(candidate, true);
        }
        WebNode root = crawl.root();
        if (root == null) {
            return unscored(candidate, true);
        }

        try {
            double pageScore = pageRanker.calculateScore(root.page(), queryKeywords);
            double siteScore = siteRanker.calculateTreeScore(root, queryKeywords);
            return new SearchResult(candidate.title(), candidate.url(), candidate.description(),
                    candidate.originalRank(), pageScore, siteScore, crawl.partial());
        } catch (RuntimeException failure) {
            return unscored(candidate, crawl.partial());
        }
    }

    private static SearchResult unscored(SearchCandidate candidate, boolean partial) {
        return new SearchResult(candidate.title(), candidate.url(), candidate.description(),
                candidate.originalRank(), null, null, partial, false, List.of(), List.of());
    }

    private static double sortableScore(SearchResult result) {
        return result.scored() && result.siteScore() != 0 ? result.siteScore() : 0;
    }

    public static final class UpstreamFailure extends RuntimeException {
        public UpstreamFailure(Throwable cause) {
            super(cause);
        }

        public HttpStatus status() {
            return getCause() instanceof TavilySearchService.SearchFailure failure
                    ? failure.status : HttpStatus.BAD_GATEWAY;
        }
    }
}
