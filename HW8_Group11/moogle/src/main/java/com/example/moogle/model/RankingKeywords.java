package com.example.moogle.model;

import java.util.List;

public record RankingKeywords(List<String> queryPhrases, List<String> queryTokens, List<Keyword> musicTerms) {
    public RankingKeywords {
        queryPhrases = queryPhrases == null ? List.of() : List.copyOf(queryPhrases);
        queryTokens = queryTokens == null ? List.of() : List.copyOf(queryTokens);
        musicTerms = musicTerms == null ? List.of() : List.copyOf(musicTerms);
    }
}
