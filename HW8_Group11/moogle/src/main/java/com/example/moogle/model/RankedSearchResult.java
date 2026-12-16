package com.example.moogle.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

/** Response shape reserved for the v1.2 ranked endpoint. */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record RankedSearchResult(@JsonUnwrapped SearchResult candidate, String rankSource,
                                 Double rankScore, Double fallbackScore, Boolean keywordMatched) {}
