package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.SiteScore;
import com.example.moogle.model.SubPageScore;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Site Ranking (member D).
 *
 * <p>Aggregates page scores over a site tree with one depth-first traversal:
 * {@code treeScore(node) = pageScore(node.page) + 0.5 * sum(treeScore(child))}.
 * The root is depth 0, its children contribute 0.5x, grandchildren 0.25x, and so on.
 * Negative scores are kept; nothing is normalised or rounded.
 *
 * <p>Page scores always come from {@link PageRanker}; the term-frequency formula is
 * deliberately not duplicated here. {@link #scoreTree} also reports each sub-page's own
 * (undecayed) page score in depth-first pre-order, excluding the root page, as required by
 * INTERFACE.md v1.1. Time complexity is O(n) in the number of nodes (each node is scored
 * once), space is O(h) for the recursion depth h plus O(n) for the returned sub-page list.
 */
@Service
public class SiteRanker {

    /** Weight applied to the summed score of a node's children (v1 contract). */
    private static final double CHILD_DEPTH_FACTOR = 0.5;

    private final PageRanker pageRanker;

    public SiteRanker(PageRanker pageRanker) {
        this.pageRanker = Objects.requireNonNull(pageRanker, "pageRanker");
    }

    /** Total site score; kept for the v1 contract and equal to {@code scoreTree(...).siteScore()}. */
    public double calculateTreeScore(WebNode root, List<Keyword> keywords) {
        return scoreTree(root, keywords).siteScore();
    }

    /**
     * Scores the whole tree in a single pass.
     *
     * @return the root page score, the aggregated site score and every sub-page's own page
     *         score (pre-order, depth starting at 1, root excluded)
     * @throws IllegalArgumentException if {@code root} or {@code keywords} is null
     */
    public SiteScore scoreTree(WebNode root, List<Keyword> keywords) {
        if (root == null) {
            throw new IllegalArgumentException("root must not be null");
        }
        if (keywords == null) {
            throw new IllegalArgumentException("keywords must not be null");
        }
        List<SubPageScore> subPages = new ArrayList<>();
        NodeScore rootScore = visit(root, 0, keywords, subPages);
        return new SiteScore(rootScore.pageScore(), rootScore.treeScore(), subPages);
    }

    private NodeScore visit(WebNode node, int depth, List<Keyword> keywords, List<SubPageScore> subPages) {
        WebPage page = node.page();
        double pageScore = pageRanker.calculateScore(page, keywords);
        if (depth > 0) {
            subPages.add(new SubPageScore(page.title(), page.url(), depth, pageScore));
        }
        double childrenSum = 0.0;
        for (WebNode child : node.children()) {
            childrenSum += visit(child, depth + 1, keywords, subPages).treeScore();
        }
        return new NodeScore(pageScore, pageScore + CHILD_DEPTH_FACTOR * childrenSum);
    }

    private record NodeScore(double pageScore, double treeScore) {}
}