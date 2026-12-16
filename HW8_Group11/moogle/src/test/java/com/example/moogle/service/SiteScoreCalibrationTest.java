package com.example.moogle.service;

import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class SiteScoreCalibrationTest {
    private static final double EPSILON = 1e-9;
    private static final double CHILD_DECAY = 0.5;
    private static final double FIXED_CHILD_SHARE = 0.2;

    @Test
    void comparesFourFormulasOnSingleLayerTrees() {
        var highRoot = check("high root, no children", 80, List.of(), 80, 80, 80, 80);
        check("high root, low child", 80, List.of(20), 90, 90, 60, 68);
        check("low root, high child", 20, List.of(100), 70, 70, 140.0 / 3, 36);
        var manyLow = check("lower root, three low children", 50, List.of(30, 30, 30), 95, 65, 38, 46);
        check("equal quality, one child", 60, List.of(60), 90, 90, 60, 60);
        check("equal quality, three children", 60, List.of(60, 60, 60), 150, 90, 60, 60);
        check("all scores at 100", 100, List.of(100, 100, 100), 250, 150, 100, 100);

        assertTrue(manyLow.sum() > highRoot.sum());
        assertTrue(manyLow.averageBonus() < highRoot.averageBonus());
        assertTrue(manyLow.normalized() < highRoot.normalized());
        assertTrue(manyLow.fixedShare() < highRoot.fixedShare());
    }

    @Test
    void excludesFailedChildrenButIncludesFormallyScoredZeros() {
        // 兩個失敗子頁未出現在 CrawlResult.root 的可用子樹。
        checkPartial("two failures, one success", new CrawlResult(tree(70, 40), true), 90, 90, 60, 64);
        checkPartial("all children failed", new CrawlResult(tree(70), true), 70, 70, 70, 70);
        checkPartial("one failure, one scored zero", new CrawlResult(tree(70, 0), true),
                70, 70, 140.0 / 3, 56);

        var zero = check("scored zero with another child", 70, List.of(40, 0), 90, 80, 45, 60);
        assertTrue(zero.normalized() < formulas(70, List.of(40)).normalized());
    }

    @Test
    void checksDepthDecayAgainstExistingDImplementation() {
        var root = new WebNode(page(80), List.of(
                new WebNode(page(40), List.of(tree(20))),
                tree(0)));
        var scored = new SiteRanker(new PageRanker()).scoreRankedTree(root, p -> {
            double score = Double.parseDouble(p.title());
            return new PageRelevance(score, 0, 0, score, false, false);
        });
        double raw = 80 + CHILD_DECAY * (40 + 0) + CHILD_DECAY * CHILD_DECAY * 20;
        double weight = 1 + 2 * CHILD_DECAY + CHILD_DECAY * CHILD_DECAY;
        assertEquals(raw, scored.formalScore().siteScore(), EPSILON);
        assertEquals(raw / weight, scored.relevanceScore(), EPSILON);
        System.out.printf(Locale.ROOT, "P2-06 depth | raw %.4f | denominator %.4f | normalized %.4f%n",
                raw, weight, scored.relevanceScore());
    }

    private static void checkPartial(String label, CrawlResult crawl, double a, double b, double c, double d) {
        assertTrue(crawl.partial());
        var root = crawl.root();
        check(label, Integer.parseInt(root.page().title()),
                root.children().stream().map(node -> Integer.parseInt(node.page().title())).toList(), a, b, c, d);
    }

    private static Scores check(String label, int root, List<Integer> children,
                                double a, double b, double c, double d) {
        var results = formulas(root, children);
        assertEquals(a, results.sum(), EPSILON);
        assertEquals(b, results.averageBonus(), EPSILON);
        assertEquals(c, results.normalized(), EPSILON);
        assertEquals(d, results.fixedShare(), EPSILON);
        System.out.printf(Locale.ROOT, "P2-06 %s | %.4f | %.4f | %.4f | %.4f%n", label,
                results.sum(), results.averageBonus(), results.normalized(), results.fixedShare());
        return results;
    }

    private static Scores formulas(int root, List<Integer> children) {
        if (children.isEmpty()) {
            return new Scores(root, root, root, root);
        }
        double sum = children.stream().mapToInt(Integer::intValue).sum();
        double mean = sum / children.size();
        double weightedSum = root + CHILD_DECAY * sum;
        return new Scores(weightedSum, root + CHILD_DECAY * mean,
                weightedSum / (1 + CHILD_DECAY * children.size()),
                (1 - FIXED_CHILD_SHARE) * root + FIXED_CHILD_SHARE * mean);
    }

    private static WebNode tree(int root, Integer... children) {
        return new WebNode(page(root), Stream.of(children)
                .map(child -> new WebNode(page(child), List.of())).toList());
    }

    private static WebPage page(int score) {
        return new WebPage("https://example.org/" + score, Integer.toString(score), "", List.of());
    }

    private record Scores(double sum, double averageBonus, double normalized, double fixedShare) {}
}
