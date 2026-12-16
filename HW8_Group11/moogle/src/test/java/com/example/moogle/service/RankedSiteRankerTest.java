package com.example.moogle.service;

import com.example.moogle.model.*;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class RankedSiteRankerTest {

    private static final double EPSILON = 1e-9;

    private final SiteRanker ranker =
            new SiteRanker(mock(PageRanker.class));

    private static WebNode node(
            String name,
            WebNode... children) {

        return new WebNode(
                new WebPage(
                        "https://music.example/" + name,
                        name,
                        "",
                        List.of()
                ),
                List.of(children)
        );
    }

    private static PageRelevance relevance(
            double raw,
            double normalized,
            boolean matched) {

        return new PageRelevance(
                raw,
                0.0,
                0.0,
                normalized,
                false,
                matched
        );
    }

    @Test
    void rootOnlyKeepsBothScores() {

        var root = node("root");

        var result = ranker.scoreRankedTree(
                root,
                page -> relevance(120, 75, true)
        );

        assertEquals(
                120,
                result.formalScore().rootPageScore(),
                EPSILON
        );

        assertEquals(
                120,
                result.formalScore().siteScore(),
                EPSILON
        );

        assertEquals(
                75,
                result.relevanceScore(),
                EPSILON
        );

        assertTrue(result.keywordMatched());
        assertTrue(result.formalScore().subPages().isEmpty());
    }

    @Test
    void calculatesRawAndNormalizedScoresIndependently() {

        var root = node(
                "root",
                node("a", node("a1")),
                node("b")
        );

        Map<String, PageRelevance> scores = Map.of(
                "root", relevance(100, 80, false),
                "a", relevance(40, 60, false),
                "a1", relevance(8, 20, true),
                "b", relevance(20, 40, false)
        );

        var result = ranker.scoreRankedTree(
                root,
                page -> scores.get(page.title())
        );

        assertEquals(
                100,
                result.formalScore().rootPageScore(),
                EPSILON
        );

        assertEquals(
                132,
                result.formalScore().siteScore(),
                EPSILON
        );

        assertEquals(
                60,
                result.relevanceScore(),
                EPSILON
        );

        assertTrue(result.keywordMatched());
    }

    @Test
    void keepsSubPagesInDepthFirstPreOrder() {

        var root = node(
                "root",
                node("a", node("a1")),
                node("b")
        );

        var result = ranker.scoreRankedTree(
                root,
                page -> relevance(10, 50, false)
        );

        var subPages =
                result.formalScore().subPages();

        assertEquals(
                List.of("a", "a1", "b"),
                subPages.stream()
                        .map(SubPageScore::title)
                        .toList()
        );

        assertEquals(
                List.of(1, 2, 1),
                subPages.stream()
                        .map(SubPageScore::depth)
                        .toList()
        );

        for (var subPage : subPages) {

            assertEquals(
                    10,
                    subPage.pageScore(),
                    EPSILON
            );
        }
    }

    @Test
    void evaluatesEachNodeExactlyOnce() {

        var root = node(
                "root",
                node("a", node("a1")),
                node("b")
        );

        AtomicInteger calls = new AtomicInteger();

        Map<String, Integer> visited =
                new HashMap<>();

        ranker.scoreRankedTree(
                root,
                page -> {

                    calls.incrementAndGet();

                    visited.merge(
                            page.url(), 1, Integer::sum);

                    return relevance(10, 50, false);
                }
        );

        assertEquals(4, calls.get());
        assertEquals(4, visited.size());

        assertTrue(
                visited.values().stream()
                        .allMatch(count -> count == 1)
        );
    }

    @Test
    void sameRelevanceIsNotInflatedByMoreChildren() {

        var smallTree = node("root");

        var largeTree = node(
                "root",
                node("a", node("a1"), node("a2")),
                node("b", node("b1")),
                node("c")
        );

        var small = ranker.scoreRankedTree(
                smallTree,
                page -> relevance(10, 80, false)
        );

        var large = ranker.scoreRankedTree(
                largeTree,
                page -> relevance(10, 80, false)
        );

        assertEquals(
                80,
                small.relevanceScore(),
                EPSILON
        );

        assertEquals(
                80,
                large.relevanceScore(),
                EPSILON
        );

        assertTrue(
                large.formalScore().siteScore()
                        > small.formalScore().siteScore()
        );
    }

    @Test
    void preservesNegativeScores() {

        var root = node(
                "root",
                node("a")
        );

        var result = ranker.scoreRankedTree(
                root,
                page -> relevance(-20, -30, false)
        );

        assertEquals(
                -30,
                result.formalScore().siteScore(),
                EPSILON
        );

        assertEquals(
                -30,
                result.relevanceScore(),
                EPSILON
        );

        assertFalse(result.keywordMatched());
    }

    @Test
    void keywordMatchCanComeFromGrandchild() {

        var root = node(
                "root",
                node("a", node("a1"))
        );

        var result = ranker.scoreRankedTree(
                root,
                page -> relevance(
                        10,
                        50,
                        page.title().equals("a1")
                )
        );

        assertTrue(result.keywordMatched());
    }

    @Test
    void noKeywordMatchRemainsFalse() {

        var root = node(
                "root",
                node("a"),
                node("b")
        );

        var result = ranker.scoreRankedTree(
                root,
                page -> relevance(10, 50, false)
        );

        assertFalse(result.keywordMatched());
    }

    @Test
    void rejectsInvalidInputs() {

        var root = node("root");

        assertThrows(
                IllegalArgumentException.class,
                () -> ranker.scoreRankedTree(
                        null,
                        page -> relevance(10, 50, false)
                )
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> ranker.scoreRankedTree(
                        root, null)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> ranker.scoreRankedTree(
                        root, page -> null)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> ranker.scoreRankedTree(
                        root,
                        page -> new PageRelevance(
                                null,
                                0,
                                0,
                                50,
                                false,
                                false
                        )
                )
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> ranker.scoreRankedTree(
                        root,
                        page -> relevance(
                                Double.NaN, 50, false)
                )
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> ranker.scoreRankedTree(
                        root,
                        page -> relevance(
                                10, Double.NaN, false)
                )
        );
    }
}