package com.example.moogle.model;

import java.util.Objects;

public record SearchCandidate(String title, String url, String description, int originalRank) {
    public SearchCandidate {
        title = Objects.requireNonNullElse(title, "");
        description = Objects.requireNonNullElse(description, "");
    }
}
