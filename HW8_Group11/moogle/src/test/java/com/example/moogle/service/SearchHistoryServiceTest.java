package com.example.moogle.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SearchHistoryServiceTest {
    private final SearchHistoryService history = new SearchHistoryService();

    @Test
    void mergesNormalizedQueriesAndPreservesTheFirstDisplayText() {
        history.record("Ｔａｙｌｏｒ　Swift 歌詞");
        history.record("taylor\t swift 歌詞");
        history.record("Taylor Swift Album");
        history.record("Taylor Swift");
        history.record("Other Artist");

        assertEquals(List.of("Ｔａｙｌｏｒ　Swift 歌詞", "Taylor Swift Album"),
                history.suggestions("  TAYLOR SWIFT ", 8));
    }

    @Test
    void breaksCountTiesByNormalizedTextAndAppliesTheLimit() {
        history.record("Lyrics Z");
        history.record("lyrics Ａ");
        history.record("Lyrics M");

        assertEquals(List.of("lyrics Ａ", "Lyrics M"), history.suggestions("lyrics", 2));
    }

    @Test
    void readingSuggestionsDoesNotIncreaseCounts() {
        history.record("song z");
        history.record("song a");
        history.suggestions("song z", 8);
        history.suggestions("song", 1);
        history.record("song z");

        assertEquals(List.of("song z", "song a"), history.suggestions("song", 8));
        history.record("song a");
        assertEquals(List.of("song a", "song z"), history.suggestions("song", 8));
    }

    @Test
    void keepsExistingQueriesAndCountsWhenCapacityIsReached() {
        for (int i = 0; i < 500; i++) {
            history.record("track " + i);
        }
        history.record("track overflow");
        history.record("TRACK 499");

        assertEquals(500, history.suggestions("track", 501).size());
        assertEquals(List.of("track 499", "track 0"), history.suggestions("track", 2));
        assertEquals(List.of(), history.suggestions("overflow", 8));
    }

    @Test
    void returnsNoSuggestionsForAnEmptyHistoryBlankQueryOrNonpositiveLimit() {
        assertEquals(List.of(), history.suggestions("song", 8));
        history.record("　");
        history.record("song lyrics");

        assertEquals(List.of(), history.suggestions("　", 8));
        assertEquals(List.of(), history.suggestions("song", 0));
        assertEquals(List.of(), history.suggestions("song", -1));
    }
}
