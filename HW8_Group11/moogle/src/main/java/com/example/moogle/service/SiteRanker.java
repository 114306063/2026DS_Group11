package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankedSiteScore;
import com.example.moogle.model.SiteScore;
import com.example.moogle.model.SubPageScore;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Site Ranking (member D).
 *
 * Supports both the legacy raw tree score (v1.1)
 * and the normalized site relevance score (v1.2).
 */
@Service
public class SiteRanker {

    private static final double CHILD_DEPTH_FACTOR = 0.5;

    private final PageRanker pageRanker;

    public SiteRanker(PageRanker pageRanker) {
        this.pageRanker = Objects.requireNonNull(
                pageRanker, "pageRanker");
    }

    // ==================================================
    // Legacy v1.1 API
    // ==================================================

    public double calculateTreeScore(
            WebNode root,
            List<Keyword> keywords) {

        return scoreTree(root, keywords).siteScore();
    }

    public SiteScore scoreTree(
            WebNode root,
            List<Keyword> keywords) {

        if (root == null) {
            throw new IllegalArgumentException(
                    "root must not be null");
        }

        if (keywords == null) {
            throw new IllegalArgumentException(
                    "keywords must not be null");
        }

        List<SubPageScore> subPages =
                new ArrayList<>();

        NodeScore rootScore =
                visit(root, 0, keywords, subPages);

        return new SiteScore(
                rootScore.pageScore(),
                rootScore.treeScore(),
                subPages
        );
    }

    private NodeScore visit(
            WebNode node,
            int depth,
            List<Keyword> keywords,
            List<SubPageScore> subPages) {

        WebPage page = node.page();

        double pageScore =
                pageRanker.calculateScore(page, keywords);

        if (depth > 0) {

            subPages.add(
                    new SubPageScore(
                            page.title(),
                            page.url(),
                            depth,
                            pageScore
                    )
            );
        }

        double childrenSum = 0.0;

        for (WebNode child : node.children()) {

            childrenSum += visit(
                    child,
                    depth + 1,
                    keywords,
                    subPages
            ).treeScore();
        }

        return new NodeScore(
                pageScore,
                pageScore
                        + CHILD_DEPTH_FACTOR * childrenSum
        );
    }

    private record NodeScore(
            double pageScore,
            double treeScore) {
    }

    // ==================================================
    // Ranked v1.2 API
    // ==================================================

    /**
     * Calculates raw and normalized scores in one DFS.
     *
     * Each page is evaluated exactly once by pageScorer.
     * Sub-pages are returned in depth-first pre-order.
     */
    public RankedSiteScore scoreRankedTree(
            WebNode root,
            Function<WebPage, PageRelevance> pageScorer) {

        if (root == null) {
            throw new IllegalArgumentException(
                    "root must not be null");
        }

        if (pageScorer == null) {
            throw new IllegalArgumentException(
                    "pageScorer must not be null");
        }

        List<SubPageScore> subPages =
                new ArrayList<>();

        RankedNodeScore rootScore = visitRanked(
                root,
                0,
                pageScorer,
                subPages
        );

        SiteScore formalScore = new SiteScore(
                rootScore.pageScore(),
                rootScore.treeScore(),
                subPages
        );

        double relevanceScore =
                rootScore.weightedRelevance()
                        / rootScore.weightSum();

        return new RankedSiteScore(
                formalScore,
                relevanceScore,
                rootScore.keywordMatched()
        );
    }

    private RankedNodeScore visitRanked(
            WebNode node,
            int depth,
            Function<WebPage, PageRelevance> pageScorer,
            List<SubPageScore> subPages) {

        WebPage page = node.page();

        // Evaluate each node exactly once.
        PageRelevance relevance =
                pageScorer.apply(page);

        if (relevance == null) {
            throw new IllegalArgumentException(
                    "pageScorer returned null");
        }

        Double legacyScore =
                relevance.legacyPageScore();

        double normalizedScore =
                relevance.relevanceScore();

        if (legacyScore == null
                || !Double.isFinite(legacyScore)
                || !Double.isFinite(normalizedScore)) {

            throw new IllegalArgumentException(
                    "Formal page scores must be finite");
        }

        double pageScore = legacyScore;

        // Keep raw sub-page scores in DFS pre-order.
        if (depth > 0) {

            subPages.add(
                    new SubPageScore(
                            page.title(),
                            page.url(),
                            depth,
                            pageScore
                    )
            );
        }

        double childrenRawSum = 0.0;
        double childrenWeightedSum = 0.0;
        double childrenWeightSum = 0.0;

        boolean keywordMatched =
                relevance.keywordMatched();

        for (WebNode child : node.children()) {

            RankedNodeScore childScore = visitRanked(
                    child,
                    depth + 1,
                    pageScorer,
                    subPages
            );

            childrenRawSum += childScore.treeScore();

            childrenWeightedSum +=
                    childScore.weightedRelevance();

            childrenWeightSum +=
                    childScore.weightSum();

            keywordMatched |=
                    childScore.keywordMatched();
        }

        double treeScore =
                pageScore
                        + CHILD_DEPTH_FACTOR * childrenRawSum;

        double weightedRelevance =
                normalizedScore
                        + CHILD_DEPTH_FACTOR
                        * childrenWeightedSum;

        double weightSum =
                1.0
                        + CHILD_DEPTH_FACTOR
                        * childrenWeightSum;

        return new RankedNodeScore(
                pageScore,
                treeScore,
                weightedRelevance,
                weightSum,
                keywordMatched
        );
    }

    private record RankedNodeScore(
            double pageScore,
            double treeScore,
            double weightedRelevance,
            double weightSum,
            boolean keywordMatched) {
    }
}