package com.example.moogle.model;

import java.util.Objects;

public record RankedSiteScore(SiteScore formalScore, double relevanceScore, boolean keywordMatched) {
    public RankedSiteScore {
        Objects.requireNonNull(formalScore, "formalScore");
    }
}
