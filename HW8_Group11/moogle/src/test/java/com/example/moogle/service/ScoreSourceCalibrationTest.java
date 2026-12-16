package com.example.moogle.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;

import static com.example.moogle.service.RelevancePrototype.Policy.CONTRACT_V12;
import static com.example.moogle.service.ScoringFixtures.page;
import static org.junit.jupiter.api.Assertions.*;

class ScoreSourceCalibrationTest {
    private static final double EPSILON = 1e-9;
    private static final String FILLER = "Recorded in several sessions with extensive production notes. ";
    private final RelevancePrototype relevance = new RelevancePrototype();
    private final FallbackScoringPrototype fallback = new FallbackScoringPrototype();

    @Test
    void comparesSameVersionScoresBeforeAndAfterDiscount() {
        var cases = List.of(
                new Sample("Bohemian Rhapsody", "Bohemian Rhapsody", "Bohemian Rhapsody song album " + FILLER.repeat(100),
                        "Bohemian Rhapsody song album", 3, "same theme and exact counts"),
                new Sample("Queen", "Royal household", "History of the monarchy", "Queen music band lyrics album", 0,
                        "misleading summary"),
                new Sample("Imagine", "Studio notes", FILLER.repeat(300) + "Imagine song album singer",
                        "Imagine", 3, "sparse long body"),
                new Sample("Yesterday", "Yesterday", "Recording notes", "", 2, "title only"),
                new Sample("Love", "Release notes", "Love song album lyrics", "Love song", 3, "body only"),
                new Sample("Love", "", "", "", 0, "empty fields"),
                new Sample("周杰倫", "藝人介紹", "周杰倫 歌曲 專輯", "周杰倫 歌曲 ".repeat(50), 3, "repeated summary"),
                new Sample("晴天", "Release notes", "晴天 歌曲 album", "　晴天\t歌曲 ALBUM ", 3, "mixed language and spaces"),
                new Sample("Bohemian Rhapsody", "Studio notes", "Bohemian Rhapsody song, album.",
                        " BOHEMIAN\t RHAPSODY SONG, ALBUM. ", 3, "case, whitespace and punctuation"));
        var available = new ArrayList<Observation>();
        for (var sample : cases) {
            var terms = ScoringFixtures.terms(sample.query());
            double formal = relevance.scorePage(page(sample.title(), sample.body()), terms.legacy(),
                    terms.ranking(), CONTRACT_V12).relevanceScore();
            var summary = fallback.scoreSummary(sample.title(), sample.snippet(), terms.ranking());
            if (summary.isEmpty()) {
                assertEquals("empty fields", sample.label());
                System.out.printf("ADV source case=%s formal=%.4f summary=absent%n", sample.label(), formal);
                continue;
            }
            double raw = summary.orElseThrow().relevanceScore();
            var sameText = relevance.scorePage(page(sample.title(), sample.snippet()), terms.legacy(),
                    terms.ranking(), CONTRACT_V12);
            assertEquals(sameText.relevanceScore(), raw, EPSILON);
            assertNull(summary.orElseThrow().legacyPageScore());
            assertTrue(Double.isFinite(raw));
            available.add(new Observation(formal, raw));
            System.out.printf(Locale.ROOT, "ADV source case=%s query=%s grade=%d formal=%.4f raw=%.4f%n",
                    sample.label(), sample.query(), sample.grade(), formal, raw);
            if (List.of("same theme and exact counts", "title only", "mixed language and spaces",
                    "case, whitespace and punctuation").contains(sample.label())) {
                assertEquals(formal, raw, EPSILON);
            }
        }
        assertEquals(8, available.size());

        // 兩個同 query 的人工標記對照：摘要污染 false-positive，以及真摘要超過次相關正文。
        var comparisons = List.of(
                comparison("Queen", "Queen household", "Queen band lyrics album", 0,
                        "Queen studio notes", "band album", 2),
                comparison("Love", "Love", "Love song album lyrics", 3,
                        "Love", "General studio notes about a song album", 1));
        for (double factor : new double[]{1, 0.9, 0.8, 0.7}) {
            double delta = available.stream().mapToDouble(o -> discount(o.raw(), factor) - o.formal()).average().orElseThrow();
            long higher = available.stream().filter(o -> discount(o.raw(), factor) > o.formal() + EPSILON).count();
            long incorrect = comparisons.stream().filter(pair -> {
                int actual = discount(pair.raw(), factor) > pair.formal() ? 1 : -1; // 同分沿用 WEB 優先
                return actual != Integer.compare(pair.summaryGrade(), pair.formalGrade());
            }).count();
            System.out.printf(Locale.ROOT,
                    "ADV factor=%.1f meanDelta=%+.4f higher=%d/%d incorrect=%d/%d pairMargins=%+.4f,%+.4f%n",
                    factor, delta, higher, available.size(), incorrect, comparisons.size(),
                    discount(comparisons.get(0).raw(), factor) - comparisons.get(0).formal(),
                    discount(comparisons.get(1).raw(), factor) - comparisons.get(1).formal());
        }
        assertTrue(comparisons.stream().allMatch(p -> Double.isFinite(p.raw()) && Double.isFinite(p.formal())));
        var misleading = comparisons.get(0);
        assertTrue(misleading.raw() > misleading.formal());
        assertTrue(discount(misleading.raw(), 0.7) < misleading.formal());
        var relevant = comparisons.get(1);
        assertTrue(relevant.raw() > relevant.formal());
        assertTrue(discount(relevant.raw(), 0.7) < relevant.formal());
        assertEquals(-10, discount(-10, 0.7));
    }

    private Pair comparison(String query, String summaryTitle, String snippet, int summaryGrade,
                            String formalTitle, String body, int formalGrade) {
        var terms = ScoringFixtures.terms(query);
        OptionalDouble summary = fallback.scoreSummary(summaryTitle, snippet, terms.ranking())
                .stream().mapToDouble(score -> score.relevanceScore()).findFirst();
        double formal = relevance.scorePage(page(formalTitle, body), terms.legacy(), terms.ranking(),
                CONTRACT_V12).relevanceScore();
        return new Pair(summary.orElseThrow(), formal, summaryGrade, formalGrade);
    }

    private static double discount(double raw, double factor) {
        return Math.min(raw, raw * factor);
    }

    private record Sample(String query, String title, String body, String snippet, int grade, String label) {}
    private record Observation(double formal, double raw) {}
    private record Pair(double raw, double formal, int summaryGrade, int formalGrade) {}
}
