package com.example.moogle.service;

import com.example.moogle.model.RankedSearchResult;
import com.example.moogle.model.SearchResult;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.Locale;
import static org.junit.jupiter.api.Assertions.*;

class RelatedKeywordServiceTest {
    private final RelatedKeywordService service = new RelatedKeywordService();

    private static RankedSearchResult result(String host, String title, String text, int originalRank) {
        return new RankedSearchResult(new SearchResult(title, "https://" + host + "/music", text,
                originalRank, null, null, true, false, List.of(), List.of()), "SUMMARY", 30.0, 30.0, true);
    }

    @Test void extractsNamesAndWorksFromActualText() {
        var results = List.of(result("a.example", "Queen: Freddie Mercury and Brian May", "Freddie Mercury performed Bohemian Rhapsody.", 9),
                result("b.example", "Bohemian Rhapsody", "Freddie Mercury and Brian May performed Live Aid.", 1));
        var terms = service.extract("Queen", results);
        assertTrue(terms.contains("Freddie Mercury"), terms.toString());
        assertTrue(terms.contains("Bohemian Rhapsody"), terms.toString());
        assertFalse(terms.stream().anyMatch(t -> t.equalsIgnoreCase("queen")));
    }

    @Test void finalRankNotOriginalRankControlsWeight() {
        var first = result("a.example", "Velvet", "", 10);
        var second = result("b.example", "Cobalt", "", 1);
        assertEquals(List.of("Velvet"), service.extract("query", List.of(first, second), Map.of(), 1));
        assertEquals(List.of("Cobalt"), service.extract("query", List.of(second, first), Map.of(), 1));
    }

    @Test void excludesSixthResult() {
        List<RankedSearchResult> items = new ArrayList<>();
        for (int i = 0; i < 5; i++) items.add(result("a" + i + ".example", "music", "", i + 1));
        items.add(result("six.example", "Unicorn", "Unicorn", 6));
        assertTrue(service.extract("query", items).isEmpty());
    }

    @Test void countsIndependentHostsNotDuplicatePages() {
        var a = result("a.example", "Velvet", "", 1);
        var duplicate = result("www.a.example", "Velvet", "Velvet Velvet Velvet", 2);
        var b = result("b.example", "Cobalt", "Cobalt Cobalt", 3);
        var c = result("c.example", "Cobalt", "", 4);
        assertEquals(List.of("Cobalt"), service.extract("query", List.of(a, duplicate, b, c), Map.of(), 1));
    }

    @Test void prefersCrossSiteEvidence() {
        var a = result("a.example", "Velvet", "Velvet Velvet Velvet Velvet Velvet Velvet", 1);
        var b = result("b.example", "Cobalt", "Cobalt", 2);
        var c = result("c.example", "Cobalt", "Cobalt", 3);
        var d = result("d.example", "Cobalt", "Cobalt", 4);
        assertEquals(List.of("Cobalt"), service.extract("query", List.of(a,b,c,d), Map.of(), 1));
    }

    @Test void usesRootTextWhenProvidedAndFallsBackToSummary() {
        var a = result("a.example", "Music", "Velvet", 1);
        assertEquals(List.of("Velvet"), service.extract("query", List.of(a)));
        assertEquals(List.of("Cobalt"), service.extract("query", List.of(a), Map.of(a.candidate().url(), "Cobalt"), 8));
        assertEquals(List.of("Velvet"), service.extract("query", List.of(a), Map.of(a.candidate().url(), " "), 8));
    }

    @Test void extractsQuotedChineseJapaneseAndKoreanTerms() {
        var results = List.of(result("a.example", "周杰倫《七里香》", "《七里香》 《夜曲》", 1),
                result("b.example", "米津玄師「打上花火」", "「打上花火」", 2),
                result("c.example", "방탄소년단", "방탄소년단", 3));
        var terms = service.extract("周杰倫", results);
        assertTrue(terms.contains("七里香"), terms.toString());
        assertTrue(terms.contains("打上花火"), terms.toString());
        assertTrue(terms.contains("방탄소년단"), terms.toString());
        assertFalse(terms.contains("周杰倫"));
    }

    @Test void normalizesCaseWidthAndRemovesQueryAndStopWords() {
        var a = result("a.example", "Ｔａｙｌｏｒ Swift", "Taylor SWIFT music the Velvet VELVET", 1);
        var terms = service.extract("Taylor Swift", List.of(a));
        assertEquals(1L, terms.stream().filter(t -> t.toLowerCase(Locale.ROOT).equals("velvet")).count());
        assertFalse(terms.stream().anyMatch(t -> List.of("taylor", "swift", "taylor swift", "music", "the").contains(t.toLowerCase(Locale.ROOT))));
    }

    @Test void outputChangesWhenContentChangesForSameQuery() {
        var a = result("a.example", "Velvet", "", 1);
        var b = result("a.example", "Cobalt", "", 1);
        assertNotEquals(service.extract("same query", List.of(a)), service.extract("same query", List.of(b)));
    }

    @Test void topKIsBoundedAndDeterministic() {
        var a = result("a.example", "zebra amber velvet cobalt ruby emerald sapphire quartz opal jade", "", 1);
        var terms = service.extract("query", List.of(a), Map.of(), 99);
        assertEquals(8, terms.size());
        assertEquals(List.of("amber", "cobalt", "emerald"), service.extract("query", List.of(a), Map.of(), 3));
        assertEquals(terms, service.extract("query", List.of(a), Map.of(), 99));
    }

    @Test void returnsEmptyInsteadOfInventingSuffixes() {
        assertTrue(service.extract("query", List.of()).isEmpty());
        assertTrue(service.extract("", List.of(result("a.example", "Velvet", "", 1))).isEmpty());
        assertTrue(service.extract("query", List.of(result("a.example", "the music", "query", 1))).isEmpty());
        assertTrue(service.extract("query", List.of(result("a.example", "Velvet", "", 1)), Map.of(), 0).isEmpty());
    }

    @Test void ignoresUrlsMarkupAndBoundedTail() {
        var a = result("a.example", "<b>Velvet</b> https://example.org/SecretName", "music ".repeat(1200) + "Unicorn", 1);
        var terms = service.extract("query", List.of(a));
        assertEquals(List.of("Velvet"), terms);
    }

    @Test void removesCitationAndNavigationNoise() {
        var a = result("a.example", "cite note references",
                "citation bibliography retrieved archived Velvet", 1);
        assertEquals(List.of("Velvet"), service.extract("query", List.of(a)));
    }

    @Test void prefersCompleteNamesOverRedundantTokens() {
        var a = result("a.example", "Freddie Mercury",
                "Freddie Mercury", 1);
        var b = result("b.example", "Freddie Mercury",
                "Freddie Mercury", 2);
        var terms = service.extract("Queen", List.of(a, b));
        assertTrue(terms.contains("Freddie Mercury"), terms.toString());
        assertFalse(terms.contains("Freddie"), terms.toString());
        assertFalse(terms.contains("Mercury"), terms.toString());
    }

    @Test void retainsSingleWordsWithBroaderIndependentEvidence() {
        var a = result("a.example", "Freddie Mercury", "", 1);
        var b = result("b.example", "Mercury", "Mercury", 2);
        var c = result("c.example", "Mercury", "Mercury", 3);
        var terms = service.extract("query", List.of(a, b, c));
        assertTrue(terms.contains("Mercury"), terms.toString());
    }
}
