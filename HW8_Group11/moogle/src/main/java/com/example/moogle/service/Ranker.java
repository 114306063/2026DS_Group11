package com.example.moogle.service;

import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.Keyword;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SearchResult;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.http.HttpStatus;

public class Ranker {

    private static final Comparator<SearchResult> RESULT_ORDER = Comparator
            .comparingDouble((SearchResult result) -> result.siteScore() == 0 ? 0 : result.siteScore())
            .reversed()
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
        CrawlResult crawl = crawler.crawl(candidate.url(), deadline);
        WebNode root = crawl.root();
        boolean partial = crawl.partial() || root == null;
        if (root == null) {
            var fallback = new WebPage(candidate.url(), candidate.title(), candidate.description(), List.of());
            root = new WebNode(fallback, List.of());
        }

        double pageScore = pageRanker.calculateScore(root.page(), queryKeywords);
        double siteScore = siteRanker.calculateTreeScore(root, queryKeywords);
        return new SearchResult(candidate.title(), candidate.url(), candidate.description(),
                candidate.originalRank(), pageScore, siteScore, partial);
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
