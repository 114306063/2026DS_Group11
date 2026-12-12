package com.example.moogle.model;

import java.util.List;

public record SiteScore(double rootPageScore, double siteScore, List<SubPageScore> subPages) {
    public SiteScore {
        if (!Double.isFinite(rootPageScore) || !Double.isFinite(siteScore)) {
            throw new IllegalArgumentException("Ranking scores must be finite");
        }
        subPages = subPages == null ? List.of() : List.copyOf(subPages);
    }
}
