package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankingKeywords;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.example.moogle.service.RelevancePrototype.Policy.CONTRACT_V12;
import static com.example.moogle.service.ScoringFixtures.page;
import static org.junit.jupiter.api.Assertions.*;

class ScoringStabilityTest {
    private final RelevancePrototype relevance = new RelevancePrototype();

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  \t\n", "　"})
    void keywordInputRejectsAbsentOrNormalizedBlankQueries(String query) {
        assertThrows(IllegalArgumentException.class, () -> new KeywordService().getKeywords(query));
    }

    @Test
    void missingTitleAndBodyFollowWebPageContract() {
        var terms = ScoringFixtures.terms("Queen");
        var empty = relevance.scorePage(page(null, null), terms.legacy(), terms.ranking(), CONTRACT_V12);
        assertEquals(new PageRelevance(0.0, 0, 0, 0, false, false), empty);
        var titleOnly = relevance.scorePage(page("Queen", null), terms.legacy(), terms.ranking(), CONTRACT_V12);
        assertEquals(titleOnly, relevance.scorePage(page("Queen", ""), terms.legacy(), terms.ranking(), CONTRACT_V12));
        assertTrue(titleOnly.queryMatched());
        assertTrue(new FallbackScoringPrototype().scoreSummary(null, null, terms.ranking()).isEmpty());
    }

    @Test
    void extremeRepeatedParagraphsSaturateAcrossAllPolicies() {
        var terms = ScoringFixtures.terms("Imagine");
        String paragraph = "Imagine 🎵 song album lyrics. ";
        for (var policy : RelevancePrototype.Policy.values()) {
            var five = relevance.scorePage(page(null, paragraph.repeat(5)), terms.legacy(), terms.ranking(), policy);
            var many = relevance.scorePage(page(null, paragraph.repeat(40_000)), terms.legacy(), terms.ranking(), policy);
            assertEquals(five, many);
            assertEquals(many, relevance.scorePage(page(null, paragraph.repeat(40_000)),
                    terms.legacy(), terms.ranking(), policy));
            assertWithinPolicyBounds(many, policy);
        }
    }

    @Test
    void unicodePunctuationAndPhraseBoundariesStayLiteral() {
        var terms = ScoringFixtures.terms("P!nk");
        var ascii = relevance.scorePage(page("P!NK", "Ｐ！ｎｋ 登台"), terms.legacy(), terms.ranking(), CONTRACT_V12);
        var folded = relevance.scorePage(page("ｐ！ｎｋ", "p!nk 登台"), terms.legacy(), terms.ranking(), CONTRACT_V12);
        assertEquals(ascii, folded);
        assertTrue(ascii.queryMatched());
        assertFalse(relevance.scorePage(page("xp!nk P!nks", ""), terms.legacy(), terms.ranking(), CONTRACT_V12).queryMatched());
        var chinese = ScoringFixtures.terms("晴天");
        assertTrue(relevance.scorePage(page(null, "周杰倫演唱晴天🎵"), chinese.legacy(),
                chinese.ranking(), CONTRACT_V12).queryMatched());
        var phrase = ScoringFixtures.terms("Bohemian Rhapsody");
        assertEquals(relevance.scorePage(page("Bohemian Rhapsody", ""), phrase.legacy(), phrase.ranking(),
                        CONTRACT_V12).queryRelevance(),
                relevance.scorePage(page("Bohemian and Rhapsody", ""), phrase.legacy(), phrase.ranking(),
                        CONTRACT_V12).queryRelevance());
    }

    @Test
    void extremeWeightsAndEmptyEvidenceStayFiniteWithinTheirOwnVersionBounds() {
        var terms = new RankingKeywords(List.of("love"), List.of("love"),
                List.of(new Keyword("album", "music", Integer.MAX_VALUE),
                        new Keyword("dictionary", "non_music_specific", Integer.MIN_VALUE)));
        for (var policy : RelevancePrototype.Policy.values()) {
            for (String body : List.of("", " love album ".repeat(20), " dictionary ".repeat(20))) {
                var result = relevance.scorePage(page("", body), terms.musicTerms(), terms, policy);
                assertTrue(Double.isFinite(result.legacyPageScore()));
                assertWithinPolicyBounds(result, policy);
            }
        }
    }

    private static void assertWithinPolicyBounds(PageRelevance result, RelevancePrototype.Policy policy) {
        double minMusic = policy == CONTRACT_V12 ? -1 : 0;
        double minScore = policy == CONTRACT_V12 ? -30 : 0;
        assertTrue(Double.isFinite(result.queryRelevance()) && result.queryRelevance() >= 0 && result.queryRelevance() <= 1);
        assertTrue(Double.isFinite(result.musicRelevance()) && result.musicRelevance() >= minMusic
                && result.musicRelevance() <= 1);
        assertTrue(Double.isFinite(result.relevanceScore()) && result.relevanceScore() >= minScore - 1e-9
                && result.relevanceScore() <= 100);
    }
}
