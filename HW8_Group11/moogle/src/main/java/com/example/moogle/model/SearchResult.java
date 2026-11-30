package com.example.moogle.model;

import java.util.Objects;

public record SearchResult(String title, String url, String description, int originalRank,
                           double pageScore, double siteScore, boolean partial) {
    public SearchResult {
        title = Objects.requireNonNullElse(title, "");
        description = Objects.requireNonNullElse(description, "");
        if (!Double.isFinite(pageScore) || !Double.isFinite(siteScore)) {
            throw new IllegalArgumentException("Ranking scores must be finite");
        }
    }
}
