package com.example.moogle.service;

import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.Keyword;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.QueryPlan;
import com.example.moogle.model.RankingKeywords;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static com.example.moogle.service.RelevancePrototype.Policy.CANDIDATE;
import static com.example.moogle.service.RelevancePrototype.Policy.CANDIDATE_WITH_NO_QUERY_PENALTY;
import static com.example.moogle.service.RelevancePrototype.Policy.CONTRACT_V12;
import static org.junit.jupiter.api.Assertions.*;

class ScoringPrototypeTest {
    private static final double EPSILON = 1e-9;
    private final RelevancePrototype relevance = new RelevancePrototype();
    private final FallbackScoringPrototype fallback = new FallbackScoringPrototype();
    private final KeywordService keywordService = new KeywordService();

    @Test
    void prioritizesAimerOverGenericMusicAndMeasuresNoQueryPenalty() {
        var related = page("Aimer", "Japanese singer and artist with songs");
        var generic = page("music song album lyrics", "music song album lyrics ".repeat(100));
        var a = compare("Aimer: artist", "Aimer", related);
        var b = compare("Aimer: generic", "Aimer", generic);
        assertTrue(a.legacyPageScore() < b.legacyPageScore());
        assertTrue(a.relevanceScore() > b.relevanceScore());
        var others = inputs("Aimer");
        double without = relevance.scorePage(generic, others.legacy(), others.ranking(), CANDIDATE).relevanceScore();
        assertEquals(without * 0.10, b.relevanceScore(), EPSILON);
    }

    @Test
    void repeatedMusicSaturatesAndCannotOutrankTaylorSwift() {
        var related = compare("Taylor: artist", "Taylor Swift", page("Taylor Swift", "Singer and songwriter"));
        var stuffed = compare("Taylor: music x1000", "Taylor Swift", page("", "music ".repeat(1000)));
        var fewer = compare("Taylor: music x5", "Taylor Swift", page("", "music ".repeat(5)));
        assertEquals(fewer.musicRelevance(), stuffed.musicRelevance());
        assertTrue(related.relevanceScore() > stuffed.relevanceScore());
    }

    @Test
    void completePhraseBeatsDispersedTokensAndContractDoesNotCountItsTokensTwice() {
        var phrase = page("Taylor Swift", "");
        var dispersed = page("Taylor and Swift", "");
        var a = compare("Taylor: phrase", "Taylor Swift", phrase);
        var b = compare("Taylor: dispersed", "Taylor Swift", dispersed);
        assertTrue(a.queryRelevance() > b.queryRelevance());
        var terms = inputs("Taylor Swift");
        var exact = relevance.scorePage(phrase, terms.legacy(), terms.ranking(), CONTRACT_V12);
        var independent = relevance.scorePage(page("Taylor Swift and Taylor", ""), terms.legacy(),
                terms.ranking(), CONTRACT_V12);
        assertEquals(0.375, exact.queryRelevance(), EPSILON);
        assertEquals(0.5625, independent.queryRelevance(), EPSILON);
    }

    @Test
    void queenBandBeatsRoyaltyAndExpansionDoesNotBecomeCore() {
        var query = new QueryPlan("Queen", "Queen music band");
        var band = compare("Queen: band", query.originalQuery(), page("Queen", "music band album singer"));
        var royalty = compare("Queen: royalty", query.originalQuery(), page("Queen", "British royal family"));
        var expandedOnly = compare("Queen: expanded terms only", query.originalQuery(), page("Music band", "album"));
        assertTrue(band.relevanceScore() > royalty.relevanceScore());
        assertEquals(0, expandedOnly.queryRelevance());
    }

    @ParameterizedTest
    @ValueSource(strings = {"周杰倫", "米津玄師", "방탄소년단", "宇多田ヒカル", "AC/DC", "P!nk",
            "!!!", "Girls' Generation", "Bohemian Rhapsody Queen"})
    void matchesMultilingualAndPunctuatedQueriesLiterally(String query) {
        var terms = inputs(query);
        var result = relevance.scorePage(page("", "介紹" + query.toUpperCase(Locale.ROOT) + "歌曲"),
                terms.legacy(), terms.ranking(), CANDIDATE);
        assertTrue(result.queryMatched());
        assertBounds(result);
    }

    @Test
    void asciiBoundariesAndCoreMusicOverlapAreExplicit() {
        var terms = new RankingKeywords(List.of("song"), List.of("song"),
                List.of(new Keyword("song", "music_specific", 4)));
        assertFalse(relevance.scorePage(page("songs song_1", ""), List.of(), terms, CANDIDATE).queryMatched());
        assertEquals(0, relevance.scorePage(page("song", ""), List.of(), terms, CANDIDATE).musicRelevance());
    }

    @Test
    void contractKeepsSignedEvidenceAndDistinguishesMatchedZero() {
        var music = List.of(new Keyword("song", "music_specific", 4), new Keyword("dictionary", "non_music_specific", -4));
        var terms = new RankingKeywords(List.of(), List.of("a", "b"), music);
        var expected = relevance.scorePage(page("a", "a song song song song song"), List.of(), terms, CONTRACT_V12);
        assertEquals(0.5, expected.queryRelevance(), EPSILON);
        assertEquals(0.5, expected.musicRelevance(), EPSILON);
        assertEquals(50, expected.relevanceScore(), EPSILON);
        var negative = relevance.scorePage(page("", "dictionary ".repeat(5)), List.of(), terms, CONTRACT_V12);
        assertEquals(-15, negative.relevanceScore(), EPSILON);
        var cancelled = relevance.scorePage(page("", "song dictionary"), List.of(), terms, CONTRACT_V12);
        assertEquals(0, cancelled.relevanceScore());
        assertTrue(cancelled.keywordMatched());
        assertFalse(relevance.scorePage(page("", ""), List.of(), terms, CONTRACT_V12).keywordMatched());
    }

    @Test
    void summaryCanOutrankLowRelevanceCrawledResultInOfflineSimulation() {
        var terms = inputs("SNSD");
        var urban = page("Urban Dictionary", "SNSD definition dictionary slang");
        var wiki = new SearchCandidate("SNSD", "https://www.wikipedia.org", "SNSD singer band album music", 2);
        var fandom = new SearchCandidate("SNSD", "https://www.fandom.com", "SNSD music song lyrics album", 3);
        double legacy = relevance.scorePage(urban, terms.legacy(), terms.ranking(), CONTRACT_V12).legacyPageScore();
        var web = new SiteRanker(new PageRanker()).scoreRankedTree(new WebNode(urban, List.of()),
                page -> relevance.scorePage(page, terms.legacy(), terms.ranking(), CONTRACT_V12));
        double wikiScore = fallback.discountedSummaryScore(fallback.scoreSummary(wiki.title(), wiki.description(),
                terms.ranking()).orElseThrow());
        double fandomScore = fallback.discountedSummaryScore(fallback.scoreSummary(fandom.title(), fandom.description(),
                terms.ranking()).orElseThrow());
        System.out.printf(Locale.ROOT, "SNSD legacy WEB %.4f, v1.2 WEB %.4f, Wikipedia SUMMARY %.4f, Fandom SUMMARY %.4f%n",
                legacy, web.relevanceScore(), wikiScore, fandomScore);
        assertTrue(wikiScore > web.relevanceScore());
        assertTrue(fandomScore > web.relevanceScore());
        var ranked = List.of(new Selected("Urban Dictionary", web.relevanceScore(), true),
                        new Selected("Wikipedia", wikiScore, true), new Selected("Fandom", fandomScore, true))
                .stream().sorted(Comparator.comparingDouble(Selected::score).reversed())
                .map(Selected::source).toList();
        assertEquals(List.of("Fandom", "Wikipedia", "Urban Dictionary"), ranked);
        assertTrue(fallback.scoreCandidate(wiki, null, terms.ranking()).orElseThrow() > web.relevanceScore());
        assertTrue(fallback.scoreSummary("Generic lyrics", "", terms.ranking()).isEmpty());
        assertNull(fallback.scoreSummary("SNSD", null, terms.ranking()).orElseThrow().legacyPageScore());
    }

    @Test
    void missingFallbackFieldsDoNotReceiveTheirWeight() {
        var terms = inputs("SNSD").ranking();
        var titleOnly = new SearchCandidate("SNSD", "https://example.org", "　", 1);
        var snippetOnly = new SearchCandidate(null, "https://example.org", "SNSD", 1);
        assertTrue(fallback.scoreCandidate(titleOnly, null, terms).orElseThrow() <= 45);
        assertTrue(fallback.scoreCandidate(snippetOnly, null, terms).orElseThrow() <= 30);
        assertEquals(25, fallback.scoreCandidate(null, 1, terms).orElseThrow());
        assertEquals(0, fallback.scoreCandidate(null, 0, terms).orElseThrow());
        for (Double invalid : new Double[]{null, Double.NaN, Double.POSITIVE_INFINITY, -0.01, 1.01}) {
            assertTrue(fallback.scoreCandidate(null, invalid, terms).isEmpty());
            assertEquals(fallback.scoreCandidate(titleOnly, null, terms),
                    fallback.scoreCandidate(titleOnly, invalid, terms));
        }
        assertTrue(fallback.scoreSummary(null, "　", null).isEmpty());
        assertTrue(fallback.scoreCandidate(new SearchCandidate("　", "https://example.org", null, 1),
                null, terms).isEmpty());
        assertBounds(relevance.scorePage(null, null, null, CANDIDATE));
        double fallbackScore = fallback.scoreCandidate(new SearchCandidate("SNSD", "https://example.org",
                "SNSD song lyrics", 1), 0.99, terms).orElseThrow();
        assertTrue(Double.isFinite(fallbackScore) && fallbackScore >= 0 && fallbackScore <= 100);
    }

    @Test
    void zeroAndPartialStillSelectAnAvailableFormalScore() {
        var terms = inputs("SNSD");
        var empty = page("", "");
        var low = new SiteRanker(new PageRanker()).scoreRankedTree(new WebNode(empty, List.of()),
                page -> relevance.scorePage(page, terms.legacy(), terms.ranking(), CONTRACT_V12));
        var summary = fallback.scoreSummary("SNSD", "music", terms.ranking()).orElseThrow();
        for (boolean partial : List.of(false, true)) {
            var crawl = new CrawlResult(new WebNode(empty, List.of()), partial);
            // E 的離線接線示意，以正式評分存在性判斷來源。
            var chosen = Optional.of(low).map(score -> new Selected("WEB", score.relevanceScore(), crawl.partial()))
                    .orElseGet(() -> new Selected("SUMMARY", fallback.discountedSummaryScore(summary), crawl.partial()));
            assertEquals(new Selected("WEB", 0, partial), chosen);
        }
    }

    @Test
    void extremeInputsStayFiniteAndDeterministic() {
        for (String text : List.of("x".repeat(300), "🎵", "????????", "r".repeat(10_000), "　")) {
            var terms = new RankingKeywords(List.of(text), List.of(), List.of());
            var result = relevance.scorePage(page(text, null), null, terms, CANDIDATE);
            assertBounds(result);
            assertEquals(result, relevance.scorePage(page(text, null), null, terms, CANDIDATE));
        }
    }

    @Test
    void comparesActualTreeWeightAndFixedMaximumScale() {
        var root = page("60", "");
        var child = page("60", "");
        var grandchild = page("60", "");
        var sites = new SiteRanker(new PageRanker());
        for (var tree : List.of(new WebNode(root, List.of()),
                new WebNode(root, List.of(new WebNode(child, List.of(new WebNode(grandchild, List.of()))))))) {
            var result = sites.scoreRankedTree(tree, p -> new PageRelevance(60.0, 0.6, 0.6, 60, true, true));
            double fixed = result.formalScore().siteScore() / 4.75;
            double average = result.relevanceScore();
            System.out.printf(Locale.ROOT, "Scale: child count %d, raw %.4f, fixed %.4f, actual average %.4f%n",
                    result.formalScore().subPages().size(), result.formalScore().siteScore(), fixed, average);
            assertEquals(60, average, EPSILON);
            assertTrue(fixed < 45 && average > 45);
        }
    }

    private PageRelevance compare(String label, String query, WebPage page) {
        var terms = inputs(query);
        var contract = relevance.scorePage(page, terms.legacy(), terms.ranking(), CONTRACT_V12);
        var candidate = relevance.scorePage(page, terms.legacy(), terms.ranking(), CANDIDATE);
        var penalized = relevance.scorePage(page, terms.legacy(), terms.ranking(), CANDIDATE_WITH_NO_QUERY_PENALTY);
        assertBounds(candidate);
        assertBounds(penalized);
        System.out.printf(Locale.ROOT, "%s | legacy %.4f | contract %.4f | candidate %.4f | penalty %.4f%n",
                label, contract.legacyPageScore(), contract.relevanceScore(), candidate.relevanceScore(),
                penalized.relevanceScore());
        return penalized;
    }

    private Inputs inputs(String query) {
        var legacy = keywordService.getKeywords(query);
        String normalized = RelevancePrototype.normalize(query);
        var tokens = legacy.stream().filter(k -> "core".equals(k.category()))
                .map(Keyword::keyword).filter(term -> !term.contains(" ")).toList();
        var music = legacy.stream().filter(k -> !"core".equals(k.category())).toList();
        return new Inputs(legacy, new RankingKeywords(List.of(normalized), tokens, music));
    }

    private static void assertBounds(PageRelevance result) {
        assertTrue(Double.isFinite(result.queryRelevance()) && result.queryRelevance() >= 0 && result.queryRelevance() <= 1);
        assertTrue(Double.isFinite(result.musicRelevance()) && result.musicRelevance() >= 0 && result.musicRelevance() <= 1);
        assertTrue(Double.isFinite(result.relevanceScore()) && result.relevanceScore() >= 0 && result.relevanceScore() <= 100);
    }

    private static WebPage page(String title, String body) {
        return new WebPage("https://example.org", title, body, List.of());
    }

    private record Inputs(List<Keyword> legacy, RankingKeywords ranking) {}

    private record Selected(String source, double score, boolean partial) {}
}
