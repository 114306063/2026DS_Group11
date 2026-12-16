package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankingKeywords;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static com.example.moogle.service.RelevancePrototype.Policy.CANDIDATE_WITH_NO_QUERY_PENALTY;
import static com.example.moogle.service.RelevancePrototype.Policy.CONTRACT_V12;
import static org.junit.jupiter.api.Assertions.*;

class ScoringTextScopeTest {
    private enum Section { MAIN, ARTICLE, BODY, NAV, FOOTER, ASIDE, RECOMMENDED, ACCOUNT }

    private record TextBlock(Section section, String text) {}

    private record Fixture(String title, List<TextBlock> blocks) {}

    private record Scores(PageRelevance whole, PageRelevance main, PageRelevance withoutNavFooter) {}

    private static final String QUERY = "Bohemian Rhapsody";
    private static final String ARTICLE = "Queen recorded Bohemian Rhapsody for the album A Night at the Opera.";
    private static final TextBlock NAV = new TextBlock(Section.NAV, ("Bohemian Rhapsody song lyrics ").repeat(12));
    private static final TextBlock FOOTER = new TextBlock(Section.FOOTER, "Music song lyrics archive");
    private static final TextBlock ASIDE = new TextBlock(Section.ASIDE, "Latest album and singer interviews");
    private static final TextBlock RECOMMENDED = new TextBlock(Section.RECOMMENDED, "Bohemian Rhapsody song lyrics and music video");
    private static final TextBlock ACCOUNT = new TextBlock(Section.ACCOUNT, "請登入或註冊。Sign in or register.");
    private final RelevancePrototype scorer = new RelevancePrototype();
    private final List<Keyword> legacy = new KeywordService().getKeywords(QUERY);
    private final RankingKeywords terms = new RankingKeywords(List.of("bohemian rhapsody"),
            List.of("bohemian", "rhapsody"), legacy.stream().filter(k -> !k.category().equals("core")).toList());

    @Test
    void navigationAndRecommendationsCreateFalseQueryEvidence() {
        var related = evaluate("related article", new Fixture("Queen recording notes",
                List.of(NAV, new TextBlock(Section.ARTICLE, ARTICLE), ASIDE, ACCOUNT, FOOTER)));
        var navOnly = evaluate("unrelated article, navigation only", new Fixture("Account help",
                List.of(NAV, new TextBlock(Section.MAIN, "Change your profile settings."), ACCOUNT, FOOTER)));
        var recommended = evaluate("unrelated article, navigation and recommendations", new Fixture("Account help",
                List.of(NAV, new TextBlock(Section.MAIN, "Change your profile settings."), ASIDE,
                        RECOMMENDED, ACCOUNT, FOOTER)));

        assertTrue(navOnly.whole().queryMatched());
        assertFalse(navOnly.withoutNavFooter().queryMatched());
        assertTrue(recommended.withoutNavFooter().queryMatched());
        assertFalse(recommended.main().queryMatched());
        assertTrue(related.main().queryMatched());
        assertTrue(related.main().relevanceScore() > recommended.main().relevanceScore());
        assertTrue(recommended.whole().relevanceScore() >= related.whole().relevanceScore());
    }

    @Test
    void cleanOrdinaryBodyRetainsEvidenceWithoutMainOrArticle() {
        var fixture = new Fixture("Recording notes", List.of(NAV, new TextBlock(Section.BODY, ARTICLE),
                ASIDE, RECOMMENDED, ACCOUNT, FOOTER));
        var scores = evaluate("no main or article", fixture);
        assertFalse(scores.main().queryMatched());
        var fallback = score(fixture.title(), text(fixture, List.of(Section.BODY)), CONTRACT_V12);
        System.out.printf(Locale.ROOT, "P2-15 clean body fallback | %.4f%n", fallback.relevanceScore());
        assertTrue(fallback.queryMatched());
        assertTrue(fallback.relevanceScore() < scores.withoutNavFooter().relevanceScore());
    }

    @Test
    void shortMainCanPreferAdjacentCleanTextOrAlreadyAvailableSummary() {
        var fixture = new Fixture("Recording notes", List.of(NAV, new TextBlock(Section.MAIN, "Introduction"),
                new TextBlock(Section.BODY, ARTICLE), RECOMMENDED, ACCOUNT, FOOTER));
        var scores = evaluate("short main", fixture);
        var clean = score(fixture.title(), text(fixture, List.of(Section.MAIN, Section.BODY)), CONTRACT_V12);
        var summary = new FallbackScoringPrototype().scoreSummary(fixture.title(), ARTICLE, terms).orElseThrow();
        System.out.printf(Locale.ROOT, "P2-15 short main recovery | adjacent %.4f | summary %.4f%n",
                clean.relevanceScore(), FallbackScoringPrototype.discountedSummaryScore(summary));
        assertFalse(scores.main().queryMatched());
        assertTrue(clean.queryMatched());
        assertNull(summary.legacyPageScore());
    }

    private Scores evaluate(String label, Fixture fixture) {
        String whole = text(fixture, List.of(Section.values()));
        String main = text(fixture, List.of(Section.MAIN, Section.ARTICLE));
        String withoutNavFooter = text(fixture, List.of(Section.MAIN, Section.ARTICLE, Section.BODY,
                Section.ASIDE, Section.RECOMMENDED, Section.ACCOUNT));
        var scores = new Scores(score(fixture.title(), whole, CONTRACT_V12),
                score(fixture.title(), main, CONTRACT_V12), score(fixture.title(), withoutNavFooter, CONTRACT_V12));
        System.out.printf(Locale.ROOT, "P2-15 %s | legacy %.4f/%.4f/%.4f | contract %.4f/%.4f/%.4f"
                        + " | candidate %.4f/%.4f/%.4f%n", label,
                scores.whole().legacyPageScore(), scores.main().legacyPageScore(), scores.withoutNavFooter().legacyPageScore(),
                scores.whole().relevanceScore(), scores.main().relevanceScore(), scores.withoutNavFooter().relevanceScore(),
                score(fixture.title(), whole, CANDIDATE_WITH_NO_QUERY_PENALTY).relevanceScore(),
                score(fixture.title(), main, CANDIDATE_WITH_NO_QUERY_PENALTY).relevanceScore(),
                score(fixture.title(), withoutNavFooter, CANDIDATE_WITH_NO_QUERY_PENALTY).relevanceScore());
        return scores;
    }

    private PageRelevance score(String title, String body, RelevancePrototype.Policy policy) {
        return scorer.scorePage(new WebPage("https://example.org", title, body, List.of()), legacy, terms, policy);
    }

    private static String text(Fixture fixture, List<Section> included) {
        return fixture.blocks().stream().filter(block -> included.contains(block.section()))
                .map(TextBlock::text).collect(Collectors.joining("\n"));
    }
}
