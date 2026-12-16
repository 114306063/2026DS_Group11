package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static com.example.moogle.service.RelevancePrototype.Policy.CONTRACT_V12;
import static com.example.moogle.service.ScoringFixtures.page;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ScoringDiagnosticsTest {
    private final PageRanker legacy = new PageRanker();
    private final RelevancePrototype prototype = new RelevancePrototype();

    @Test
    void printsThreeReadableExamplesAndReconcilesContributionsWithActualScores() {
        explain("Bohemian Rhapsody", page("Bohemian Rhapsody", "Queen song lyrics"));
        explain("Queen", page("Royal household", "Queen dictionary"));
        explain("晴天", page("周杰倫", "晴天 歌曲 album"));
    }

    private void explain(String query, WebPage page) {
        var terms = ScoringFixtures.terms(query);
        var title = page(page.title(), "");
        var body = page("", page.bodyText());
        double titleScore = legacy.calculateScore(title, terms.legacy());
        double bodyScore = legacy.calculateScore(body, terms.legacy());
        double raw = legacy.calculateScore(page, terms.legacy());
        assertEquals(raw, titleScore + bodyScore);
        var scored = prototype.scorePage(page, terms.legacy(), terms.ranking(), CONTRACT_V12);
        assertEquals(raw, scored.legacyPageScore());
        System.out.printf(Locale.ROOT,
                "ADV explain query=%s version=v1.1 title=%.2f body=%.2f raw=%.2f final=%.2f normalized=none"
                        + " | offline-v1.2 Q=%.4f M=%.4f final=%.4f%n",
                query, titleScore, bodyScore, raw, raw, scored.queryRelevance(),
                scored.musicRelevance(), scored.relevanceScore());
        double sum = 0;
        for (Keyword keyword : terms.legacy()) {
            var oneTerm = java.util.List.of(keyword);
            double titleContribution = legacy.calculateScore(title, oneTerm);
            double bodyContribution = legacy.calculateScore(body, oneTerm);
            sum += titleContribution + bodyContribution;
            if (titleContribution != 0 || bodyContribution != 0) {
                boolean originalQueryMatch = terms.ranking().queryPhrases().contains(keyword.keyword())
                        && keyword.category().equals("core");
                System.out.printf(Locale.ROOT, "ADV hit [%s] originalQuery=%s weight=%d title=%+.2f body=%+.2f%n",
                        keyword.keyword(), originalQueryMatch, keyword.weight(), titleContribution, bodyContribution);
            }
        }
        assertEquals(raw, sum);
    }
}
