package com.example.moogle.service;

import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankedSearchResult;
import com.example.moogle.model.RankedSiteScore;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SearchResult;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

final class RankingV12 {

    static final double SUMMARY_DISCOUNT = 0.75;

    private static final Comparator<Result> ORDER = Comparator
            .comparing(RankingV12::comparableScore, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(result -> result.rankSource() != Source.WEB)
            .thenComparingInt(result -> result.candidate().originalRank())
            .thenComparing(result -> result.candidate().url());

    private RankingV12() {
    }

    static List<RankedSearchResult> rankWithSiteServices(
            List<SearchCandidate> candidates, CrawlBatch crawlBatch, SiteRanker siteRanker, TagService tagService,
            Function<WebPage, PageRelevance> scorePage,
            Function<SearchCandidate, Optional<PageRelevance>> scoreSummary) {
        long started = System.nanoTime();
        long[] siteNanos = {0};
        long[] pageNanos = {0};
        long[] summaryNanos = {0};
        var ranked = rank(candidates, crawlBatch,
                root -> measureScoring(siteNanos, () -> siteRanker.scoreRankedTree(root,
                        page -> measureScoring(pageNanos, () -> scorePage.apply(page)))),
                candidate -> measureScoring(summaryNanos, () -> scoreSummary.apply(candidate)));
        var response = toResponse(ranked.stream().map(result -> {
            var search = result.candidate();
            var tags = tagService.getRankedTags(search.url(), search.scored(), search.partial(), search.subPages());
            var tagged = new SearchResult(search.title(), search.url(), search.description(), search.originalRank(),
                    search.pageScore(), search.siteScore(), search.partial(), search.scored(), tags, search.subPages());
            return new Result(tagged, result.rankSource(), result.rankScore(), result.fallbackScore(),
                    result.keywordMatched());
        }).toList());
        long assembled = System.nanoTime();
        Ranker.logStage("scoring", siteNanos[0] + summaryNanos[0]);
        Ranker.logStage("page_scoring", pageNanos[0]);
        Ranker.logStage("summary_scoring", summaryNanos[0]);
        Ranker.logStage("site_aggregation", siteNanos[0] - pageNanos[0]);
        Ranker.logStage("sort_and_assemble", assembled - started - siteNanos[0] - summaryNanos[0]);
        return response;
    }

    private static <T> T measureScoring(long[] elapsed, Supplier<T> score) {
        long started = System.nanoTime();
        try {
            return score.get();
        } finally {
            elapsed[0] += System.nanoTime() - started;
        }
    }

    static List<Result> rank(List<SearchCandidate> candidates, CrawlBatch crawlBatch,
                             Function<WebNode, RankedSiteScore> scoreSite,
                             Function<SearchCandidate, Optional<PageRelevance>> scoreSummary) {
        List<CrawlResult> crawls = crawlBatch.results();
        if (candidates.size() != crawls.size()) {
            throw new IllegalArgumentException("Each search candidate must have one crawl result");
        }

        List<Result> results = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            results.add(rankCandidate(candidates.get(i), crawls.get(i), scoreSite, scoreSummary));
        }
        // Upstream normally sends unique URLs. Prefer valid formal data if one URL arrives twice.
        var unique = new HashMap<String, Result>();
        for (var result : results) {
            unique.merge(result.candidate().url(), result, RankingV12::preferForSameUrl);
        }
        return sort(List.copyOf(unique.values()));
    }

    private static Result preferForSameUrl(Result first, Result second) {
        if ((first.rankSource() == Source.WEB) != (second.rankSource() == Source.WEB)) {
            return first.rankSource() == Source.WEB ? first : second;
        }
        return ORDER.compare(first, second) <= 0 ? first : second;
    }


    private static Result rankCandidate(SearchCandidate candidate, CrawlResult crawl,
                                        Function<WebNode, RankedSiteScore> scoreSite,
                                        Function<SearchCandidate, Optional<PageRelevance>> scoreSummary) {
        WebNode root = crawl.root();
        boolean partial = crawl.partial() || root == null;
        if (root != null) {
            try {
                return web(candidate, scoreSite.apply(root), partial, List.of());
            } catch (RuntimeException failure) {
                // A site-scoring failure only degrades this candidate.
            }
        }

        try {
            var backup = scoreSummary.apply(candidate);
            if (backup.isPresent()) {
                return summary(candidate, backup.get(), partial, List.of());
            }
        } catch (RuntimeException failure) {
            // Keep the original candidate when the backup cannot be scored.
        }
        return original(candidate, partial, List.of());
    }

    static Result web(SearchCandidate candidate, RankedSiteScore score, boolean partial, List<String> tags) {
        var formal = score.formalScore();
        finiteScore(formal.rootPageScore());
        finiteScore(formal.siteScore());
        formal.subPages().forEach(page -> finiteScore(page.pageScore()));
        var result = new SearchResult(candidate.title(), candidate.url(), candidate.description(),
                candidate.originalRank(), formal.rootPageScore(), formal.siteScore(), partial, true, tags,
                formal.subPages());
        return new Result(result, Source.WEB, finiteScore(score.relevanceScore()), null, score.keywordMatched());
    }

    static Result summary(SearchCandidate candidate, PageRelevance relevance, boolean partial, List<String> tags) {
        double raw = finiteScore(relevance.relevanceScore());
        double fallback = Math.min(raw, SUMMARY_DISCOUNT * raw);
        return new Result(unscored(candidate, partial, tags), Source.SUMMARY, fallback, fallback,
                relevance.keywordMatched());
    }

    static Result original(SearchCandidate candidate, boolean partial, List<String> tags) {
        return new Result(unscored(candidate, partial, tags), Source.ORIGINAL, null, null, null);
    }

    static List<Result> sort(List<Result> candidates) {
        return candidates.stream().sorted(ORDER).toList();
    }

    static List<RankedSearchResult> toResponse(List<Result> rankedResults) {
        return rankedResults.stream()
                .map(result -> new RankedSearchResult(result.candidate(), result.rankSource().name(),
                        result.rankScore(), result.fallbackScore(), result.keywordMatched()))
                .toList();
    }

    private static SearchResult unscored(SearchCandidate candidate, boolean partial, List<String> tags) {
        return new SearchResult(candidate.title(), candidate.url(), candidate.description(),
                candidate.originalRank(), null, null, partial, false, tags, List.of());
    }

    private static Double comparableScore(Result result) {
        Double score = result.rankScore();
        return score != null && score == 0.0 ? Double.valueOf(0.0) : score;
    }

    private static double finiteScore(double score) {
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("Ranking relevance must be finite");
        }
        return score;
    }

    enum Source {
        WEB, SUMMARY, ORIGINAL
    }

    record Result(SearchResult candidate, Source rankSource, Double rankScore, Double fallbackScore,
                  Boolean keywordMatched) {}
}
