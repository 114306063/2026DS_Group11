package com.example.moogle.service;

import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SiteScoreSensitivityTest {
    private static final double EPSILON = 1e-9;
    private static final double DECAY = 0.5;
    private static final double[] FLOORS = {0.5, 0.6, 0.7, 0.8};

    @Test
    void testsAllRequestedChildCountsAndExtremeScoreProfiles() {
        int[] counts = {0, 1, 2, 3, 5, 10, 20, 50};
        int[][] pairs = {{90, 20}, {20, 90}, {60, 60}, {100, 0}, {0, 100}};
        // 手算基準：根頁 100、子頁 0。0/1 個子頁未受部分門檻限制。
        double[][] expected = {{100, 100, 100, 100}, {200.0 / 3, 200.0 / 3, 70, 80},
                {50, 60, 70, 80}};
        for (int n : counts) {
            for (int i = 0; i < FLOORS.length; i++) {
                for (var pair : pairs) {
                    var tree = node(pair[0], Collections.nCopies(n, node(pair[1], List.of())));
                    var result = score(tree, FLOORS[i]).orElseThrow();
                    double weightPercent = expected[Math.min(n, 2)][i];
                    assertEquals(pair[1] + weightPercent * (pair[0] - pair[1]) / 100,
                            result.finalScore(), EPSILON);
                    assertTrue(result.rootWeight() >= FLOORS[i]);
                    assertTrue(Double.isFinite(result.finalScore()) && result.finalScore() >= 0
                            && result.finalScore() <= 100);
                    if (pair[0] == 90) {
                        System.out.printf(Locale.ROOT, "ADV sensitivity count=%d floor=%.1f C=%.4f E=%.4f%n",
                                n, FLOORS[i], score(tree, 0).orElseThrow().finalScore(), result.finalScore());
                    }
                }
            }
        }
    }

    @Test
    void verifiesDepthOneThroughFourAndComparesEqualSizeShapes() {
        WebNode chain = node(100, List.of());
        // 從末端向外建樹。根頁固定為 80，其餘節點在連根 100 的最深頁之前為 0。
        for (int depth = 1; depth <= 4; depth++) {
            var root = node(80, List.of(chain));
            double[] normalized = {260.0 / 3, 60, 740.0 / 15, 1380.0 / 31};
            assertEquals(normalized[depth - 1], score(root, 0).orElseThrow().finalScore(), EPSILON);
            var result = score(root, 0.8).orElseThrow();
            double[] protectedScores = {84, 212.0 / 3, 468.0 / 7, 196.0 / 3};
            assertEquals(protectedScores[depth - 1], result.finalScore(), EPSILON);
            System.out.printf(Locale.ROOT, "ADV depth=%d C=%.4f E80=%.4f denominator=%.4f%n",
                    depth, score(root, 0).orElseThrow().finalScore(), result.finalScore(), 1 + result.descendantWeight());
            chain = node(0, List.of(chain));
        }
        var spread = node(80, List.of(node(0, List.of()), node(0, List.of()), node(100, List.of())));
        assertEquals(52, score(spread, 0).orElseThrow().finalScore(), EPSILON);
        assertEquals(212.0 / 3, score(spread, 0.8).orElseThrow().finalScore(), EPSILON);
        System.out.printf(Locale.ROOT, "ADV shape=three-siblings C=%.4f E80=%.4f%n",
                score(spread, 0).orElseThrow().finalScore(), score(spread, 0.8).orElseThrow().finalScore());
    }

    @Test
    void monotonicWithMixedScoresAndIndependentOfSiblingOrder() {
        var children = new ArrayList<>(List.of(node(100, List.of(node(50, List.of()))), node(0, List.of()),
                node(20, List.of())));
        for (double floor : FLOORS) {
            double baseline = score(node(80, children), floor).orElseThrow().finalScore();
            assertTrue(score(node(81, children), floor).orElseThrow().finalScore() >= baseline);
            assertTrue(score(node(80, List.of(node(100, List.of(node(51, List.of()))), children.get(1),
                    children.get(2))), floor).orElseThrow().finalScore() >= baseline);
            for (int i : List.of(1, 2)) {
                var increased = new ArrayList<>(children);
                increased.set(i, node(i == 1 ? 1 : 21, List.of()));
                assertTrue(score(node(80, increased), floor).orElseThrow().finalScore() >= baseline);
            }
            var reversed = new ArrayList<>(children);
            Collections.reverse(reversed);
            assertEquals(baseline, score(node(80, reversed), floor).orElseThrow().finalScore(), EPSILON);
        }
    }

    @Test
    void crawlFailuresAreAbsentAndRealZeroStillHasWeight() {
        // CrawlResult 只傳可評分樹和 partial，失敗數由固定資料另行交代。
        var allFailed = new CrawlResult(node(80, List.of()), true);
        var partial = new CrawlResult(node(80, List.of(node(50, List.of()), node(0, List.of()))), true);
        var rootMissing = new CrawlResult(null, true);
        var result = score(partial.root(), 0.7).orElseThrow();
        assertEquals(80, score(allFailed.root(), 0.7).orElseThrow().finalScore(), EPSILON);
        assertEquals(63.5, result.finalScore(), EPSILON);
        assertEquals(1, result.descendantWeight(), EPSILON);
        assertEquals(2, result.validCount());
        assertEquals(25, result.descendantAverage(), EPSILON);
        assertTrue(score(rootMissing.root(), 0.7).isEmpty());
        System.out.printf(Locale.ROOT,
                "ADV site source=WEB root=80 rootWeight=%.2f valid=%d failedFixture=1 avg=%.2f final=%.2f%n",
                result.rootWeight(), result.validCount(), result.descendantAverage(), result.finalScore());
    }

    private static Optional<Result> score(WebNode root, double floor) {
        if (root == null) {
            return Optional.empty();
        }
        var stats = new Descendants();
        for (WebNode child : root.children()) {
            collect(child, DECAY, stats);
        }
        double rootScore = value(root);
        if (stats.count == 0) {
            return Optional.of(new Result(rootScore, 1, 0, 0, null));
        }
        double rootWeight = Math.max(floor, 1 / (1 + stats.weight));
        double average = stats.weightedScore / stats.weight;
        return Optional.of(new Result(rootWeight * rootScore + (1 - rootWeight) * average,
                rootWeight, stats.weight, stats.count, average));
    }

    private static void collect(WebNode node, double weight, Descendants stats) {
        stats.weight += weight;
        stats.weightedScore += weight * value(node);
        stats.count++;
        for (WebNode child : node.children()) {
            collect(child, weight * DECAY, stats);
        }
    }

    private static int value(WebNode node) {
        return Integer.parseInt(node.page().title());
    }

    private static WebNode node(int score, List<WebNode> children) {
        return new WebNode(new WebPage("https://example.org", String.valueOf(score), "", List.of()), children);
    }

    private static final class Descendants {
        double weight;
        double weightedScore;
        int count;
    }

    private record Result(double finalScore, double rootWeight, double descendantWeight,
                          int validCount, Double descendantAverage) {}
}
