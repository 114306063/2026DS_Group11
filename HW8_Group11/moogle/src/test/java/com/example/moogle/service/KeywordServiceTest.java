package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class KeywordServiceTest {
    private static final String HEADER = "keyword,category,weight\n";
    private static final String DATA = HEADER + "lyrics,music_specific,4\n"
            + "歌詞,music_specific,4\nSpotify,music_platform,2\ndictionary,non_music_specific,-4\n";

    private KeywordService service(String csv) {
        return new KeywordService(() -> new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void loadsUtf8BomAndBlankRows() {
        var result = service("\uFEFF" + DATA + "\n  \n").getKeywords("BTS");
        assertTrue(result.contains(new Keyword("歌詞", "music_specific", 4)));
        assertTrue(result.contains(new Keyword("dictionary", "non_music_specific", -4)));
        assertTrue(result.contains(new Keyword("spotify", "music_platform", 2)));
    }

    @Test
    void generatesFullQueryAndTokensWithNormalization() {
        var result = service(DATA).getKeywords("  Ｔａｙｌｏｒ\t SWIFT　Swift  ");
        assertEquals(Set.of("taylor swift swift", "taylor", "swift"), coreTerms(result));
        assertTrue(result.stream().filter(k -> k.category().equals("core")).allMatch(k -> k.weight() == 5));
    }

    @Test
    void coreOverridesStaticWithoutDuplicates() {
        var result = service(DATA).getKeywords(" ＬＹＲＩＣＳ lyrics ");
        assertEquals(1L, result.stream().filter(k -> k.keyword().equals("lyrics")).count());
        assertTrue(result.contains(new Keyword("lyrics", "core", 5)));
        assertFalse(result.contains(new Keyword("lyrics", "music_specific", 4)));
    }

    @Test
    void chineseWithoutSpacesIsNotSplit() {
        assertEquals(Set.of("周杰倫"), coreTerms(service(DATA).getKeywords("周杰倫")));
        assertEquals(Set.of("周杰倫 歌詞", "周杰倫", "歌詞"), coreTerms(service(DATA).getKeywords("周杰倫 歌詞")));
    }

    @Test
    void queriesAreIsolatedAndOutputIsImmutable() {
        var subject = service(DATA);
        var first = subject.getKeywords("lyrics");
        var second = subject.getKeywords("BTS");
        assertTrue(first.contains(new Keyword("lyrics", "core", 5)));
        assertTrue(second.contains(new Keyword("lyrics", "music_specific", 4)));
        assertFalse(coreTerms(second).contains("lyrics"));
        assertThrows(UnsupportedOperationException.class, () -> first.clear());
    }

    @Test
    void rejectsInvalidCsvWithUsefulErrors() {
        for (String csv : List.of("wrong,category,weight\n", HEADER,
                HEADER + ",music_specific,4\n", HEADER + "song,unknown,4\n",
                HEADER + "song,music_specific,abc\n", HEADER + "song,music_specific,5\n",
                HEADER + "song,music_specific,-5\n", HEADER + "song,music_specific\n",
                HEADER + "\"song, lyrics\",music_specific,4\n",
                DATA + "ＬＹＲＩＣＳ,music_specific,4\n")) {
            var error = assertThrows(IllegalStateException.class, () -> service(csv).getKeywords("BTS"));
            assertTrue(error.getMessage().contains("line"));
        }
    }

    @Test
    void rejectsMissingResourceAndBlankQuery() {
        assertThrows(IllegalStateException.class, () -> new KeywordService(() -> null).getKeywords("BTS"));
        assertThrows(IllegalArgumentException.class, () -> service(DATA).getKeywords("　\t"));
        assertThrows(IllegalArgumentException.class, () -> service(DATA).getKeywords(null));
    }

    @Test
    void suffixesAreOrderedAndImmutable() {
        assertEquals(List.of("歌詞", "專輯", "歌手", "演唱會", "MV", "吉他譜"),
                KeywordService.RELATED_SEARCH_SUFFIXES);
        assertThrows(UnsupportedOperationException.class, () -> KeywordService.RELATED_SEARCH_SUFFIXES.clear());
    }
        @Test
    void loadsPackagedProductionKeywords() {
        KeywordService subject = new KeywordService();

        List<Keyword> result = subject.getKeywords("Taylor Swift");

        assertTrue(result.contains(
                new Keyword("lyrics", "music_specific", 4)));

        assertTrue(result.contains(
                new Keyword("歌詞", "music_specific", 4)));

        assertTrue(result.contains(
                new Keyword("dictionary", "non_music_specific", -4)));

        assertTrue(result.contains(
                new Keyword("taylor swift", "core", 5)));

        assertTrue(result.contains(
                new Keyword("taylor", "core", 5)));

        assertTrue(result.contains(
                new Keyword("swift", "core", 5)));

        assertEquals(result.size(),
                result.stream()
                        .map(Keyword::keyword)
                        .distinct()
                        .count());
    }
    private Set<String> coreTerms(List<Keyword> keywords) {
        return keywords.stream().filter(k -> k.category().equals("core"))
                .map(Keyword::keyword).collect(Collectors.toSet());
    }
}
