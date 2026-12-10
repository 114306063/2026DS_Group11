package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.WebNode;

import java.util.List;
import java.util.Objects;

/**
 * Site Ranking (member D).
 *
 * <p>Aggregates page scores over a site tree using a post-order traversal:
 * {@code treeScore(node) = pageScore(node.page) + 0.5 * sum(treeScore(child))}.
 * The root is depth 0, its children contribute 0.5x, grandchildren 0.25x, and so on.
 * Negative scores are kept; nothing is normalised or rounded.
 *
 * <p>Page scores always come from {@link PageRanker}; the term-frequency formula is
 * deliberately not duplicated here. Time complexity is O(n) in the number of nodes
 * (each node is scored once), space is O(h) for the recursion depth h.
 */
public class SiteRanker {

    /** Weight applied to the summed score of a node's children (v1 contract). */
    private static final double CHILD_DEPTH_FACTOR = 0.5;

    private final PageRanker pageRanker;

    public SiteRanker(PageRanker pageRanker) {
        this.pageRanker = Objects.requireNonNull(pageRanker, "pageRanker");
    }

    public double calculateTreeScore(WebNode root, List<Keyword> keywords) {
        if (root == null) {
            throw new IllegalArgumentException("root must not be null");
        }
        if (keywords == null) {
            throw new IllegalArgumentException("keywords must not be null");
        }
        return treeScore(root, keywords);
    }

    private double treeScore(WebNode node, List<Keyword> keywords) {
        double childrenSum = 0.0;
        for (WebNode child : node.children()) {
            childrenSum += treeScore(child, keywords);
        }
        return pageRanker.calculateScore(node.page(), keywords) + CHILD_DEPTH_FACTOR * childrenSum;
    }
}