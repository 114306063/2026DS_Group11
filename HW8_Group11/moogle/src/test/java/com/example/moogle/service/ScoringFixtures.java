package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.RankingKeywords;
import com.example.moogle.model.WebPage;

import java.util.List;

final class ScoringFixtures {
    private ScoringFixtures() {}

    static Terms terms(String query) {
        var legacy = new KeywordService().getKeywords(query);
        var tokens = legacy.stream().filter(k -> k.category().equals("core"))
                .map(Keyword::keyword).filter(term -> !term.contains(" ")).toList();
        var music = legacy.stream().filter(k -> !k.category().equals("core")).toList();
        return new Terms(legacy, new RankingKeywords(List.of(RelevancePrototype.normalize(query)), tokens, music));
    }

    static WebPage page(String title, String body) {
        return new WebPage("https://example.org", title, body, List.of());
    }

    record Terms(List<Keyword> legacy, RankingKeywords ranking) {}
}
