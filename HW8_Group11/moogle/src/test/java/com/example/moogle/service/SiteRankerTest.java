package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.SiteScore;
import com.example.moogle.model.SubPageScore;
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
 * keep working whether or not C's real implementation changes.
 */
class SiteRankerTest {
    private static final double DELTA = 1e-9;
    private static final List<Keyword> KEYWORDS = List.of(new Keyword("lyrics", "music", 4));

    private final PageRanker pageRanker = mock(PageRanker.class);
    private final SiteRanker siteRanker = new SiteRanker(pageRanker);

    // ---- calculateTreeScore (v1 contract) ----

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

    // ---- scoreTree (v1.1 contract) ----

    @Test
    void reportsRootSiteAndSubPageScores() {
        WebNode root = node("https://a.example/", 10,
                node("https://a.example/child", 8,
                        node("https://a.example/grandchild", 4)));

        SiteScore score = siteRanker.scoreTree(root, KEYWORDS);

        assertThat(score.rootPageScore()).isCloseTo(10.0, within(DELTA));
        assertThat(score.siteScore()).isCloseTo(15.0, within(DELTA));
        assertThat(score.subPages()).containsExactly(
                sub("https://a.example/child", 1, 8.0),
                sub("https://a.example/grandchild", 2, 4.0));
    }

    @Test
    void siteWithoutChildrenHasNoSubPagesAndSiteScoreEqualsRootScore() {
        SiteScore score = siteRanker.scoreTree(node("https://a.example/", 7.5), KEYWORDS);

        assertThat(score.subPages()).isEmpty();
        assertThat(score.rootPageScore()).isCloseTo(7.5, within(DELTA));
        assertThat(score.siteScore()).isCloseTo(7.5, within(DELTA));
    }

    @Test
    void listsSubPagesInDepthFirstPreOrderWithTheirDepths() {
        WebNode root = node("https://a.example/", 1,
                node("https://a.example/a", 2,
                        node("https://a.example/a1", 3),
                        node("https://a.example/a2", 4)),
                node("https://a.example/b", 5));

        SiteScore score = siteRanker.scoreTree(root, KEYWORDS);

        assertThat(score.subPages()).extracting(SubPageScore::url).containsExactly(
                "https://a.example/a", "https://a.example/a1",
                "https://a.example/a2", "https://a.example/b");
        assertThat(score.subPages()).extracting(SubPageScore::depth).containsExactly(1, 2, 2, 1);
    }

    @Test
    void subPageScoresAreTheirOwnUndecayedPageScoresAndKeepNegatives() {
        WebNode root = node("https://a.example/", 10,
                node("https://a.example/child", -4,
                        node("https://a.example/grandchild", 6)));

        SiteScore score = siteRanker.scoreTree(root, KEYWORDS);

        // grandchild tree = 6; child tree = -4 + 0.5*6 = -1; site = 10 + 0.5*(-1) = 9.5
        assertThat(score.siteScore()).isCloseTo(9.5, within(DELTA));
        assertThat(score.subPages()).containsExactly(
                sub("https://a.example/child", 1, -4.0),
                sub("https://a.example/grandchild", 2, 6.0));
    }

    @Test
    void calculateTreeScoreMatchesScoreTreeSiteScore() {
        WebNode root = node("https://a.example/", 10,
                node("https://a.example/one", 8, node("https://a.example/deep", 3)),
                node("https://a.example/two", -4));

        assertThat(siteRanker.calculateTreeScore(root, KEYWORDS))
                .isEqualTo(siteRanker.scoreTree(root, KEYWORDS).siteScore());
    }

    @Test
    void scoreTreeScoresEveryNodeExactlyOnce() {
        WebNode child = node("https://a.example/child", 8);
        WebNode root = node("https://a.example/", 10, child);

        siteRanker.scoreTree(root, KEYWORDS);

        verify(pageRanker, times(1)).calculateScore(eq(root.page()), same(KEYWORDS));
        verify(pageRanker, times(1)).calculateScore(eq(child.page()), same(KEYWORDS));
        verifyNoMoreInteractions(pageRanker);
    }

    @Test
    void returnedSubPageListCannotBeModified() {
        SiteScore score = siteRanker.scoreTree(
                node("https://a.example/", 10, node("https://a.example/child", 8)), KEYWORDS);

        assertThatThrownBy(() -> score.subPages().add(sub("https://a.example/x", 1, 1.0)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void scoreTreeRejectsNullRootOrKeywordsWithoutScoring() {
        assertThatThrownBy(() -> siteRanker.scoreTree(null, KEYWORDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> siteRanker.scoreTree(node("https://a.example/", 1), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAChildPageWithoutAUrl() {
        WebPage noUrl = new WebPage(null, "no url", "body", List.of());
        when(pageRanker.calculateScore(noUrl, KEYWORDS)).thenReturn(1.0);
        WebNode root = node("https://a.example/", 10, new WebNode(noUrl, List.of()));

        assertThatThrownBy(() -> siteRanker.scoreTree(root, KEYWORDS))
                .isInstanceOf(NullPointerException.class);
    }

    /** Builds a node whose page has a unique URL and stubs the page score for it. */
    private WebNode node(String url, double pageScore, WebNode... children) {
        WebPage page = new WebPage(url, "title " + url, "body", List.of());
        when(pageRanker.calculateScore(page, KEYWORDS)).thenReturn(pageScore);
        return new WebNode(page, List.of(children));
    }

    /** The SubPageScore expected for a node created by {@link #node}. */
    private static SubPageScore sub(String url, int depth, double pageScore) {
        return new SubPageScore("title " + url, url, depth, pageScore);
    }
}