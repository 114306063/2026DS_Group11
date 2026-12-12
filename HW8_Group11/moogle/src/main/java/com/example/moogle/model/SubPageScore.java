package com.example.moogle.model;

import java.util.Objects;

public record SubPageScore(String title, String url, int depth, double pageScore) {
    public SubPageScore {
        title = Objects.requireNonNullElse(title, "");
        Objects.requireNonNull(url, "url");
        if (depth < 1 || !Double.isFinite(pageScore)) {
            throw new IllegalArgumentException("A subpage requires positive depth and a finite score");
        }
    }
}
