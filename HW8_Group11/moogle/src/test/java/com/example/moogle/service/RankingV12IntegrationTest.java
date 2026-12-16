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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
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

    @Test
    void integratesSiteRankingAndTagsWithoutReinterpretingScores() {
        var web = new SearchCandidate("web", "https://genius.com/web", "", 1);
        var partial = new SearchCandidate("partial", "https://genius.com/partial", "", 2);
        var backup = new SearchCandidate("summary", "https://genius.com/summary", "", 3);
        var raw = new SearchCandidate("original", "https://genius.com/original", "", 4);
        var child = new WebNode(new WebPage("https://genius.com/child", "child", "", List.of()), List.of());
        var tags = new TagService(() -> new ByteArrayInputStream(
                "host,tag\ngenius.com,歌詞網站\n".getBytes(StandardCharsets.UTF_8)));

        var results = RankingV12.rankWithSiteServices(List.of(web, partial, backup, raw),
                batch(new CrawlResult(new WebNode(root(web).page(), List.of(child)), false),
                        new CrawlResult(new WebNode(root(partial).page(), List.of(child)), true),
                        missingRoot(), missingRoot()),
                new SiteRanker(new PageRanker()), tags,
                page -> page.title().equals("child")
                        ? new PageRelevance(12.0, 0.4, 0, 28, true, true)
                        : new PageRelevance(10.0, 0.1, 0, 7, true, true),
                candidate -> candidate.equals(backup) ? summaryScore(40) : Optional.empty());

        assertThat(results).extracting(result -> result.rankSource())
                .containsExactly("SUMMARY", "WEB", "WEB", "ORIGINAL");
        assertThat(results).extracting(result -> result.rankScore()).containsExactly(30.0, 14.0, 14.0, null);
        assertThat(results.get(1).candidate().pageScore()).isEqualTo(10.0);
        assertThat(results.get(1).candidate().siteScore()).isEqualTo(16.0);
        assertThat(results.get(1).candidate().subPages()).containsExactly(
                new SubPageScore("child", "https://genius.com/child", 1, 12));
        assertThat(results.get(1).candidate().tags()).containsExactly("歌詞網站", "爬取範圍內成功");
        assertThat(List.of(results.get(0), results.get(2), results.get(3)))
                .allSatisfy(result -> assertThat(result.candidate().tags()).containsExactly("歌詞網站"));
        assertThat(List.of(results.get(0), results.get(3))).allSatisfy(result -> {
            assertThat(result.candidate().scored()).isFalse();
            assertThat(result.candidate().siteScore()).isNull();
            assertThat(result.candidate().subPages()).isEmpty();
        });
    }

    @Test
    void keepsAValidZeroWebScoreWhenAllSelectedChildrenFail() {
        var candidate = candidate("zero", 1);
        var ranked = RankingV12.rank(List.of(candidate), batch(new CrawlResult(root(candidate), true)),
                root -> siteScore(0), item -> {
                    throw new AssertionError("A valid zero with partial crawl must not use summary");
                });
        assertThat(ranked).singleElement().satisfies(result -> {
            assertThat(result.rankSource()).isEqualTo(WEB);
            assertThat(result.rankScore()).isZero();
            assertThat(result.candidate().partial()).isTrue();
            assertThat(result.candidate().subPages()).isEmpty();
        });
    }

    @Test
    void keepsOnlyWebForADuplicateUrlEvenWhenItsSummaryWouldRankHigher() {
        var web = candidate("duplicate", 2);
        var duplicate = new SearchCandidate("backup", web.url(), "Another summary", 1);
        var other = candidate("other", 3);
        var candidates = List.of(duplicate, web, other);
        var crawls = List.of(missingRoot(), crawled(web), missingRoot());
        var expected = RankingV12.rank(candidates, new CrawlBatch(crawls, false, false),
                root -> siteScore(10), item -> summaryScore(item.equals(duplicate) ? 80 : 40));

        assertThat(expected).extracting(RankingV12.Result::rankSource).containsExactly(SUMMARY, WEB);
        assertThat(expected).extracting(result -> result.candidate().url()).containsExactly(other.url(), web.url());
        assertThat(RankingV12.rank(List.of(other, web, duplicate),
                batch(crawls.get(2), crawls.get(1), crawls.get(0)),
                root -> siteScore(10), item -> summaryScore(item.equals(duplicate) ? 80 : 40)))
                .containsExactlyElementsOf(expected);
    }

    @Test
    void fallsBackFromInvalidFormalScoresAndRejectsInvalidSummaryScores() {
        var invalidSite = candidate("invalid-site", 1);
        var invalidChild = candidate("invalid-child", 2);
        var invalidSummary = candidate("invalid-summary", 3);
        var ranked = RankingV12.rank(List.of(invalidSite, invalidChild, invalidSummary),
                batch(crawled(invalidSite), crawled(invalidChild), missingRoot()),
                root -> root.page().title().equals("invalid-site")
                        ? new RankedSiteScore(new SiteScore(8, Double.POSITIVE_INFINITY, List.of()), 30, true)
                        : new RankedSiteScore(new SiteScore(8, 10, List.of(
                                new SubPageScore("child", "https://example.com/child", 1, Double.NaN))), 30, true),
                item -> summaryScore(item.equals(invalidSummary) ? Double.NEGATIVE_INFINITY : 40));

        assertThat(ranked).extracting(RankingV12.Result::rankSource).containsExactly(SUMMARY, SUMMARY, ORIGINAL);
        assertThat(ranked).extracting(RankingV12.Result::rankScore).containsExactly(30.0, 30.0, null);
        assertThat(ranked).allSatisfy(result -> {
            assertThat(result.candidate().siteScore()).isNull();
            assertThat(result.candidate().subPages()).isEmpty();
        });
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
