package com.example.moogle.model;

import java.util.Objects;

public record QueryPlan(String originalQuery, String searchQuery) {
    public QueryPlan {
        Objects.requireNonNull(originalQuery, "originalQuery");
        Objects.requireNonNull(searchQuery, "searchQuery");
    }
}
