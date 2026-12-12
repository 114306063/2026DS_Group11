package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PageRankerTest {
    private final PageRanker ranker = new PageRanker();
    private final Keyword lyrics = new Keyword("lyrics", "core", 4);
    private final Keyword dictionary = new Keyword("dictionary", "other", -4);

    @Test
    void weighsTitleAndAppliesNegativeKeywords() {
        assertEquals(20.0, score("Lyrics", "lyrics lyrics", lyrics));
        assertEquals(24.0, score("Lyrics", "lyrics lyrics lyrics", lyrics));
        assertEquals(16.0, score("Lyrics", "lyrics lyrics dictionary", lyrics, dictionary));
        assertEquals(-4.0, score("", "dictionary", dictionary));
    }

    @Test
    void capsTitleAndBodyIndependently() {
        String repeated = "lyrics ".repeat(9);
        assertEquals(20.0, score("", repeated, lyrics));
        assertEquals(80.0, score(repeated, repeated, lyrics));
    }

    @Test
    void normalizesTextAndUsesAsciiWordBoundaries() {
        Keyword song = new Keyword("song", "core", 5);
        assertEquals(20.0, score("ＳＯＮＧ", "songs song_1 2song (Song)", song));
        assertEquals(0.0, score("", "songs", song));
    }

    @Test
    void matchesChineseSubstringsWithoutOverlappingOccurrences() {
        Keyword music = new Keyword("音樂", "core", 5);
        Keyword repeated = new Keyword("哈哈", "core", 5);
        assertEquals(5.0, score("", "流行音樂", music));
        assertEquals(5.0, score("", "哈哈哈", repeated));
    }

    @Test
    void matchesLiteralPunctuationAndCountsDifferentKeywordsIndependently() {
        Keyword phrase = new Keyword("song lyrics", "core", 5);
        Keyword punctuation = new Keyword("c++", "core", 5);
        assertEquals(9.0, score("", "song\u00A0\tlyrics", phrase, lyrics));
        assertEquals(5.0, score("", "c c++ xc++", punctuation));
        assertEquals(0.0, score("", "", lyrics));
    }

    @Test
    void reflectsEachKeywordWeightAcrossMultiplePages() {
        Keyword artist = new Keyword("artist", "core", 2);
        var keywords = List.of(lyrics, artist, dictionary);
        var first = new WebPage("https://example.org/a", "Lyrics", "lyrics artist dictionary", List.of());
        var second = new WebPage("https://example.org/b", "Artist", "dictionary dictionary", List.of());
        var third = new WebPage("https://example.org/lyrics", "", "", List.of());

        assertEquals(14.0, ranker.calculateScore(first, keywords), "first page: 16 + 2 - 4");
        assertEquals(-2.0, ranker.calculateScore(second, keywords), "second page: 6 - 8");
        assertEquals(0.0, ranker.calculateScore(third, keywords), "URL alone contributes zero");

        assertEquals(18.0, ranker.calculateScore(first,
                List.of(new Keyword("lyrics", "core", 5), artist, dictionary)), "lyrics weight +1");
        assertEquals(15.0, ranker.calculateScore(first,
                List.of(lyrics, new Keyword("artist", "core", 3), dictionary)), "artist weight +1");
        assertEquals(15.0, ranker.calculateScore(first,
                List.of(lyrics, artist, new Keyword("dictionary", "other", -3))), "dictionary weight +1");
        assertEquals(14.0, ranker.calculateScore(first, keywords), "repeat original input");
    }

    private double score(String title, String body, Keyword... keywords) {
        WebPage page = new WebPage("https://example.org/lyrics", title, body, List.of());
        return ranker.calculateScore(page, List.of(keywords));
    }
}
