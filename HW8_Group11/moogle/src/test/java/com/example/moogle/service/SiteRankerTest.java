package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * PageRanker is stubbed, so these tests exercise only the tree aggregation and
 * keep working whether or not C's real implementation has been merged.
 */
class SiteRankerTest {
    private static final double DELTA = 1e-9;
    private static final List<Keyword> KEYWORDS = List.of(new Keyword("lyrics", "music", 4));

    private final PageRanker pageRanker = mock(PageRanker.class);
    private final SiteRanker siteRanker = new SiteRanker(pageRanker);

    @Test
    void sumsRootChildAndGrandchildWithDepthDecay() {
        WebNode root = node("https://a.example/", 10,
                node("https://a.example/child", 8,
                        node("https://a.example/grandchild", 4)));

        assertThat(siteRanker.calculateTreeScore(root, KEYWORDS)).isCloseTo(15.0, within(DELTA));
    }

    @Test
    void keepsNegativeChildScoresInTheAggregate() {
        WebNode root = node("https://a.example/", 10,
                node("https://a.example/one", 8),
                node("https://a.example/two", -4));

        assertThat(siteRanker.calculateTreeScore(root, KEYWORDS)).isCloseTo(12.0, within(DELTA));
    }

    @Test
    void leafScoreEqualsItsPageScore() {
        WebNode root = node("https://a.example/", 7.5);

        assertThat(siteRanker.calculateTreeScore(root, KEYWORDS)).isCloseTo(7.5, within(DELTA));
    }

    @Test
    void doesNotClampNegativeTotalsToZero() {
        WebNode root = node("https://a.example/", -3,
                node("https://a.example/child", -4));

        assertThat(siteRanker.calculateTreeScore(root, KEYWORDS)).isCloseTo(-5.0, within(DELTA));
    }

    @Test
    void appliesHalfPerLevelAcrossMultipleBranches() {
        // 10 + 0.5*6 + 0.5*2 + 0.25*4 + 0.25*(-2) = 14.5
        WebNode root = node("https://a.example/", 10,
                node("https://a.example/a", 6,
                        node("https://a.example/a1", 4),
                        node("https://a.example/a2", -2)),
                node("https://a.example/b", 2));

        assertThat(siteRanker.calculateTreeScore(root, KEYWORDS)).isCloseTo(14.5, within(DELTA));
    }

    @Test
    void scoresEveryNodeExactlyOnceWithTheSameKeywordList() {
        WebNode child = node("https://a.example/child", 8);
        WebNode root = node("https://a.example/", 10, child);

        siteRanker.calculateTreeScore(root, KEYWORDS);

        verify(pageRanker, times(1)).calculateScore(eq(root.page()), same(KEYWORDS));
        verify(pageRanker, times(1)).calculateScore(eq(child.page()), same(KEYWORDS));
        verifyNoMoreInteractions(pageRanker);
    }

    @Test
    void acceptsAnEmptyKeywordList() {
        List<Keyword> none = List.of();
        WebPage page = new WebPage("https://a.example/", "title", "body", List.of());
        when(pageRanker.calculateScore(page, none)).thenReturn(0.0);

        assertThat(siteRanker.calculateTreeScore(new WebNode(page, List.of()), none))
                .isCloseTo(0.0, within(DELTA));
    }

    @Test
    void rejectsNullRootWithoutScoring() {
        assertThatThrownBy(() -> siteRanker.calculateTreeScore(null, KEYWORDS))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(pageRanker);
    }

    @Test
    void rejectsNullKeywordsWithoutScoring() {
        WebNode root = node("https://a.example/", 1);

        assertThatThrownBy(() -> siteRanker.calculateTreeScore(root, null))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoMoreInteractions(pageRanker);
    }

    /** Builds a node whose page has a unique URL and stubs the page score for it. */
    private WebNode node(String url, double pageScore, WebNode... children) {
        WebPage page = new WebPage(url, "title " + url, "body", List.of());
        when(pageRanker.calculateScore(page, KEYWORDS)).thenReturn(pageScore);
        return new WebNode(page, List.of(children));
    }
}