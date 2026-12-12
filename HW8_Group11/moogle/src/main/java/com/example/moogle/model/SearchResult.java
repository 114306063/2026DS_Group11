package com.example.moogle.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Objects;

// Keep the v1 response shape until the v1.1 ranked route is activated.
@JsonIgnoreProperties({"scored", "tags", "subPages"})
public record SearchResult(String title, String url, String description, int originalRank,
                           Double pageScore, Double siteScore, boolean partial,
                           boolean scored, List<String> tags, List<SubPageScore> subPages) {
    public SearchResult(String title, String url, String description, int originalRank,
                        double pageScore, double siteScore, boolean partial) {
        this(title, url, description, originalRank, pageScore, siteScore, partial, true, List.of(), List.of());
    }

    public SearchResult {
        title = Objects.requireNonNullElse(title, "");
        description = Objects.requireNonNullElse(description, "");
        tags = tags == null ? List.of() : List.copyOf(tags);
        subPages = subPages == null ? List.of() : List.copyOf(subPages);

        if (tags.size() > 3) {
            throw new IllegalArgumentException("A result can have at most three tags");
        }
        if (scored && (!isFinite(pageScore) || !isFinite(siteScore))) {
            throw new IllegalArgumentException("Scored results require finite scores");
        }
        if (!scored && (pageScore != null || siteScore != null || !subPages.isEmpty())) {
            throw new IllegalArgumentException("Unscored results cannot carry scores");
        }
    }

    private static boolean isFinite(Double score) {
        return score != null && Double.isFinite(score);
    }
}
