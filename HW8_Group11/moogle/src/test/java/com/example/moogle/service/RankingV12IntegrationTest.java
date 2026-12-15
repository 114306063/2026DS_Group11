package com.example.moogle.service;

import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankedSiteScore;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SiteScore;
import com.example.moogle.model.SubPageScore;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static com.example.moogle.service.RankingV12.Source.ORIGINAL;
import static com.example.moogle.service.RankingV12.Source.SUMMARY;
import static com.example.moogle.service.RankingV12.Source.WEB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RankingV12IntegrationTest {

    @Test
    void mixesPositiveNegativeAndZeroScoresAndPrefersWebOnATie() {
        var summaryHigh = candidate("summary-high", 1);
        var summaryTie = candidate("summary-tie", 2);
        var webTie = candidate("web-tie", 3);
        var webZero = candidate("web-zero", 4);
        var summaryNegative = candidate("summary-negative", 5);
        var original = candidate("original", 6);

        var ranked = RankingV12.rank(List.of(summaryTie, original, webZero, summaryNegative, webTie, summaryHigh),
                batch(missingRoot(), missingRoot(), crawled(webZero), missingRoot(), crawled(webTie), missingRoot()),
                root -> switch (root.page().title()) {
                    case "web-tie" -> siteScore(30);
                    case "web-zero" -> siteScore(0);
                    default -> throw new AssertionError("Unexpected formal scoring input");
                },
                candidate -> switch (candidate.title()) {
                    case "summary-high" -> summaryScore(60);
                    case "summary-tie" -> summaryScore(40);
                    case "summary-negative" -> summaryScore(-10);
                    case "original" -> Optional.empty();
                    default -> throw new AssertionError("Scored web candidate should not use backup");
                });

        assertThat(ranked).extracting(result -> result.candidate().title())
                .containsExactly("summary-high", "web-tie", "summary-tie", "web-zero", "summary-negative", "original");
        assertThat(ranked).extracting(RankingV12.Result::rankSource)
                .containsExactly(SUMMARY, WEB, SUMMARY, WEB, SUMMARY, ORIGINAL);
        assertThat(ranked).extracting(RankingV12.Result::rankScore)
                .containsExactly(45.0, 30.0, 30.0, 0.0, -10.0, null);
    }

    @Test
    void sortsASummaryOnlyBatchAndKeepsOriginalsLast() {
        var ranked = RankingV12.rank(List.of(candidate("low", 1), candidate("none", 2), candidate("high", 3)),
                batch(missingRoot(), missingRoot(), missingRoot()), unexpectedSite(),
                candidate -> switch (candidate.title()) {
                    case "low" -> summaryScore(20);
                    case "high" -> summaryScore(40);
                    default -> Optional.empty();
                });

        assertThat(ranked).extracting(result -> result.candidate().title()).containsExactly("high", "low", "none");
        assertThat(ranked).extracting(RankingV12.Result::rankSource).containsExactly(SUMMARY, SUMMARY, ORIGINAL);
        assertThat(ranked).allSatisfy(result -> {
            assertThat(result.candidate().scored()).isFalse();
            assertThat(result.candidate().pageScore()).isNull();
            assertThat(result.candidate().siteScore()).isNull();
            assertThat(result.candidate().subPages()).isEmpty();
        });
    }

    @Test
    void retainsOriginalRankAndUrlOrderWhenThereAreNoRankingScores() {
        var ranked = RankingV12.rank(List.of(candidate("early-z", 1), candidate("late", 3), candidate("early-a", 1)),
                batch(missingRoot(), missingRoot(), missingRoot()), unexpectedSite(), candidate -> Optional.empty());

        assertThat(ranked).extracting(result -> result.candidate().title())
                .containsExactly("early-a", "early-z", "late");
        assertThat(ranked).allSatisfy(result -> {
            assertThat(result.rankSource()).isEqualTo(ORIGINAL);
            assertThat(result.rankScore()).isNull();
            assertThat(result.fallbackScore()).isNull();
        });
    }

    @Test
    void degradesScoringExceptionsPerCandidateAndKeepsPartiallyCrawledWebResults() {
        var failedWeb = candidate("failed-web", 1);
        var failedSummary = candidate("failed-summary", 2);
        var partialWeb = candidate("partial-web", 3);
        var child = new SubPageScore("Available child", "https://example.com/partial-web/child", 1, 8);
        var childNode = new WebNode(new WebPage(child.url(), child.title(), "Child body", List.of()), List.of());
        var partialRoot = new WebNode(root(partialWeb).page(), List.of(childNode));

        var ranked = RankingV12.rank(List.of(failedWeb, failedSummary, partialWeb),
                batch(crawled(failedWeb), missingRoot(), new CrawlResult(partialRoot, true)),
                root -> {
                    if (root.page().title().equals("failed-web")) {
                        throw new IllegalStateException("Formal scorer failed");
                    }
                    assertThat(root.children()).containsExactly(childNode);
                    return new RankedSiteScore(new SiteScore(10, 14, List.of(child)), 70, true);
                },
                candidate -> switch (candidate.title()) {
                    case "failed-web" -> summaryScore(40);
                    case "failed-summary" -> throw new IllegalStateException("Summary scorer failed");
                    default -> throw new AssertionError("Partial web score should be kept");
                });

        assertThat(ranked).extracting(RankingV12.Result::rankSource).containsExactly(WEB, SUMMARY, ORIGINAL);
        assertThat(ranked.get(0).candidate().partial()).isTrue();
        assertThat(ranked.get(0).candidate().subPages()).containsExactly(child);
        assertThat(ranked.get(1).candidate().partial()).isFalse();
        assertThat(ranked.get(1).candidate().siteScore()).isNull();
        assertThat(ranked.get(1).fallbackScore()).isEqualTo(30.0);
        assertThat(ranked.get(2).candidate().partial()).isTrue();
        assertThat(ranked.get(2).rankScore()).isNull();
    }

    @Test
    void doesNotScoreWhenThereAreNoCandidates() {
        assertThat(RankingV12.rank(List.of(), batch(), unexpectedSite(), candidate -> {
            throw new AssertionError("No summary should be scored");
        })).isEmpty();
    }

    @Test
    void rejectsMismatchedBatchLengthsBeforeScoring() {
        assertThatThrownBy(() -> RankingV12.rank(List.of(candidate("missing", 1)), batch(),
                unexpectedSite(), candidate -> Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static CrawlBatch batch(CrawlResult... results) {
        return new CrawlBatch(List.of(results), false, false);
    }

    private static CrawlResult missingRoot() {
        return new CrawlResult(null, true);
    }

    private static CrawlResult crawled(SearchCandidate candidate) {
        return new CrawlResult(root(candidate), false);
    }

    private static WebNode root(SearchCandidate candidate) {
        return new WebNode(new WebPage(candidate.url(), candidate.title(), "Crawled body", List.of()), List.of());
    }

    private static SearchCandidate candidate(String title, int rank) {
        return new SearchCandidate(title, "https://example.com/" + title, "Search summary", rank);
    }

    private static RankedSiteScore siteScore(double relevance) {
        return new RankedSiteScore(new SiteScore(10, 10, List.of()), relevance, true);
    }

    private static Optional<PageRelevance> summaryScore(double relevance) {
        return Optional.of(new PageRelevance(null, 0.5, 0, relevance, true, true));
    }

    private static Function<WebNode, RankedSiteScore> unexpectedSite() {
        return root -> {
            throw new AssertionError("No root should be scored");
        };
    }
}
