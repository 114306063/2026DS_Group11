package com.example.moogle.service;

import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankedSiteScore;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SiteScore;
import com.example.moogle.model.SubPageScore;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RankingV12Test {

    @Test
    void keepsOfficialScoresAndSummaryRelevanceSeparateWhileMixingTheirRanks() {
        var child = new SubPageScore("Child", "https://example.com/child", 1, 8);
        var formal = new SiteScore(100, 104, List.of(child));
        var web = RankingV12.web(candidate("web", 1), new RankedSiteScore(formal, 30, true), true,
                List.of("音樂百科"));
        var summary = RankingV12.summary(candidate("summary", 2), summaryScore(60), true, List.of("歌詞網站"));
        var original = RankingV12.original(candidate("original", 3), false, List.of());

        assertThat(RankingV12.sort(List.of(web, original, summary))).containsExactly(summary, web, original);
        assertThat(web.rankSource()).isEqualTo(RankingV12.Source.WEB);
        assertThat(web.rankScore()).isEqualTo(30);
        assertThat(web.fallbackScore()).isNull();
        assertThat(web.candidate().scored()).isTrue();
        assertThat(web.candidate().pageScore()).isEqualTo(100);
        assertThat(web.candidate().siteScore()).isEqualTo(104);
        assertThat(web.candidate().subPages()).containsExactly(child);
        assertThat(web.candidate().partial()).isTrue();

        assertThat(summary.rankSource()).isEqualTo(RankingV12.Source.SUMMARY);
        assertThat(summary.rankScore()).isEqualTo(45);
        assertThat(summary.fallbackScore()).isEqualTo(45);
        assertThat(summary.candidate().tags()).containsExactly("歌詞網站");
        assertThat(summary.keywordMatched()).isTrue();
        assertThat(original.rankSource()).isEqualTo(RankingV12.Source.ORIGINAL);
        assertThat(original.rankScore()).isNull();
        assertThat(original.fallbackScore()).isNull();
        assertThat(original.keywordMatched()).isNull();
        for (var result : List.of(summary, original)) {
            assertThat(result.candidate().scored()).isFalse();
            assertThat(result.candidate().pageScore()).isNull();
            assertThat(result.candidate().siteScore()).isNull();
            assertThat(result.candidate().subPages()).isEmpty();
        }
    }

    @Test
    void breaksTiesBySourceThenOriginalRankThenUrl() {
        var summary = RankingV12.summary(candidate("summary", 1), summaryScore(40), true, List.of());
        var webLater = web("a", 3, 30);
        var webEarlier = web("b", 2, 30);
        var webEarlierSmallerUrl = web("a", 2, 30);

        assertThat(RankingV12.sort(List.of(summary, webLater, webEarlier, webEarlierSmallerUrl)))
                .containsExactly(webEarlierSmallerUrl, webEarlier, webLater, summary);
    }

    @Test
    void treatsSignedZeroAsATieAndKeepsFullPrecisionForNonZeroScores() {
        var negativeZero = web("negative-zero", 2, -0.0);
        var positiveZero = web("positive-zero", 3, 0.0);
        var summaryZero = RankingV12.summary(candidate("summary", 1), summaryScore(0.0), true, List.of());
        var slightlyHigher = web("higher", 4, 40.004);
        var slightlyLower = web("lower", 1, 40.003);

        assertThat(RankingV12.sort(List.of(positiveZero, summaryZero, slightlyLower, negativeZero, slightlyHigher)))
                .containsExactly(slightlyHigher, slightlyLower, negativeZero, positiveZero, summaryZero);
    }

    @Test
    void preservesNegativeFallbackAndUsesOriginalOrderWhenNoScoresExist() {
        var negative = RankingV12.summary(candidate("negative", 4), summaryScore(-20), true, List.of());
        var higher = RankingV12.summary(candidate("higher", 5), summaryScore(40), true, List.of());
        var originalZ = RankingV12.original(candidate("z", 1), true, List.of());
        var originalA = RankingV12.original(candidate("a", 1), true, List.of());
        var originalLater = RankingV12.original(candidate("later", 2), true, List.of());
        var input = new ArrayList<>(List.of(originalLater, originalZ, negative, originalA, higher));

        assertThat(negative.fallbackScore()).isEqualTo(-20);
        assertThat(RankingV12.sort(input)).containsExactly(higher, negative, originalA, originalZ, originalLater);
        assertThat(input).containsExactly(originalLater, originalZ, negative, originalA, higher);
        assertThat(RankingV12.sort(List.of(originalLater, originalZ, originalA)))
                .containsExactly(originalA, originalZ, originalLater);
        assertThat(RankingV12.sort(List.of())).isEmpty();
    }

    @Test
    void rejectsNonFiniteRelevanceBeforeSorting() {
        assertThatThrownBy(() -> web("web", 1, Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RankingV12.summary(candidate("summary", 1),
                summaryScore(Double.POSITIVE_INFINITY), true, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static SearchCandidate candidate(String name, int rank) {
        return new SearchCandidate(name, "https://example.com/" + name, "description", rank);
    }

    private static RankingV12.Result web(String name, int rank, double relevance) {
        return RankingV12.web(candidate(name, rank), new RankedSiteScore(new SiteScore(0, 0, List.of()),
                relevance, false), false, List.of());
    }

    private static PageRelevance summaryScore(double relevance) {
        return new PageRelevance(null, 0.5, 0, relevance, true, true);
    }
}
