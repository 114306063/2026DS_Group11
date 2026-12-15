package com.example.moogle.model;

public record PageRelevance(Double legacyPageScore, double queryRelevance, double musicRelevance,
                            double relevanceScore, boolean queryMatched, boolean keywordMatched) {}
