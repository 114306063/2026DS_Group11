package com.example.moogle.service;

import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankedSiteScore;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SearchResult;

import java.util.Comparator;
import java.util.List;

final class RankingV12 {

    private static final double SUMMARY_DISCOUNT = 0.75;

    private static final Comparator<Result> ORDER = Comparator
            .comparing(RankingV12::comparableScore, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(result -> result.rankSource() != Source.WEB)
            .thenComparingInt(result -> result.candidate().originalRank())
            .thenComparing(result -> result.candidate().url());

    private RankingV12() {
    }

    static Result web(SearchCandidate candidate, RankedSiteScore score, boolean partial, List<String> tags) {
        var formal = score.formalScore();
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
