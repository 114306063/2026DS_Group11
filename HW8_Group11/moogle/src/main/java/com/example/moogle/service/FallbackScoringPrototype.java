package com.example.moogle.service;

import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankingKeywords;
import com.example.moogle.model.SearchCandidate;

import java.util.Optional;
import java.util.OptionalDouble;

import static com.example.moogle.service.RelevancePrototype.Policy.CANDIDATE_WITH_NO_QUERY_PENALTY;
import static com.example.moogle.service.RelevancePrototype.Policy.CONTRACT_V12;

/** 僅以現有候選資料計分，空 Optional 表示沒有可用的備援分數。 */
public final class FallbackScoringPrototype {
    private static final double TITLE_WEIGHT = 0.45;
    private static final double SNIPPET_WEIGHT = 0.30;
    private static final double PROVIDER_WEIGHT = 0.25;
    private static final double SUMMARY_DISCOUNT = 0.75;
    private static final double PERCENT = 100.0;

    private final RelevancePrototype relevance = new RelevancePrototype();

    public Optional<PageRelevance> scoreSummary(String title, String snippet, RankingKeywords keywords) {
        PageRelevance score = relevance.scoreText(title, snippet, keywords, CONTRACT_V12, null);
        return score.queryMatched() ? Optional.of(score) : Optional.empty();
    }

    public static double discountedSummaryScore(PageRelevance summary) {
        double score = summary.relevanceScore();
        return Math.min(score, SUMMARY_DISCOUNT * score);
    }

    /**
     * 以固定分額限制缺資料的最高分。供應商分數是離線可選輸入，
     * 現有 SearchCandidate 沒有此欄位，實際候選可傳 null。
     */
    public OptionalDouble scoreCandidate(SearchCandidate candidate, Number providerScore, RankingKeywords keywords) {
        String title = candidate == null ? "" : RelevancePrototype.normalize(candidate.title());
        String snippet = candidate == null ? "" : RelevancePrototype.normalize(candidate.description());
        double provider = providerScore == null ? Double.NaN : providerScore.doubleValue();
        boolean hasProvider = Double.isFinite(provider) && provider >= 0 && provider <= 1;
        if (title.isEmpty() && snippet.isEmpty() && !hasProvider) {
            return OptionalDouble.empty();
        }

        double titleScore = relevance.scoreText(title, null, keywords,
                CANDIDATE_WITH_NO_QUERY_PENALTY, null).relevanceScore();
        // 以單欄最佳證據評估摘要，來源可信度由外層的 30% 反映。
        double snippetScore = relevance.scoreText(snippet, null, keywords,
                CANDIDATE_WITH_NO_QUERY_PENALTY, null).relevanceScore();
        return OptionalDouble.of(TITLE_WEIGHT * titleScore + SNIPPET_WEIGHT * snippetScore
                + (hasProvider ? PROVIDER_WEIGHT * PERCENT * provider : 0));
    }
}
