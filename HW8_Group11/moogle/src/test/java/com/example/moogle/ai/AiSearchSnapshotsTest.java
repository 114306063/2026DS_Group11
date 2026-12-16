package com.example.moogle.ai;

import com.example.moogle.model.RankedSearchResult;
import com.example.moogle.model.SearchResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class AiSearchSnapshotsTest {
    private final AtomicLong clock = new AtomicLong();
    private final AiSearchSnapshots store = new AiSearchSnapshots(true, 2, 10, clock::get);
    private static SearchResult row(String name, boolean scored) {
        return new SearchResult(name, "https://" + name + ".example/music", name + " music evidence", 1,
                scored ? 0.0 : null, scored ? 0.0 : null, true, scored, List.of(), List.of());
    }
    private static RankedSearchResult ranked(String name, String source, Double score) {
        return new RankedSearchResult(row(name, "WEB".equals(source)), source, score,
                "SUMMARY".equals(source) ? score : null, null);
    }
    private String capture(String session, String query) {
        return store.capture(session, query, "1.1", List.of(row("song", false)));
    }
    @Test void preservesServerVersionQueryAndRankOrderIncludingZero() {
        var id = store.capture("s", "Queen", "1.2", List.of(
                ranked("summary", "SUMMARY", 20.0), ranked("zero", "WEB", 0.0),
                ranked("negative", "WEB", -1.0), ranked("original", "ORIGINAL", null)));
        var evidence = store.lookup("s", id);
        assertEquals("Queen", evidence.query());
        assertEquals("1.2", evidence.version());
        assertEquals(List.of("summary", "zero", "negative"), evidence.rows().stream().map(r -> r.title()).toList());
    }
    @Test void legacyUnscoredSnippetsRemainAvailable() {
        var id = capture("s", "song");
        assertNotNull(id);
        assertEquals("1.1", store.lookup("s", id).version());
        assertEquals(1, store.lookup("s", id).rows().size());
    }
    @Test void expiresAtFixedTtlAndRejectsWrongSession() {
        var id = capture("a", "song");
        assertNull(store.lookup("b", id));
        assertNull(store.lookup(null, id));
        clock.set(9);
        assertNotNull(store.lookup("a", id));
        clock.set(10);
        assertNull(store.lookup("a", id));
    }
    @Test void lruEvictsOldestAndDoesNotChangeOtherEvidence() {
        var a = capture("s", "a");
        var b = capture("s", "b");
        assertNotNull(store.lookup("s", a));
        var c = capture("s", "c");
        assertNull(store.lookup("s", b));
        assertEquals("a", store.lookup("s", a).query());
        assertEquals("c", store.lookup("s", c).query());
    }
    @Test void firstTenOnlyAndSnapshotIsImmutable() {
        var rows = new ArrayList<SearchResult>();
        for (int i = 0; i < 12; i++) rows.add(row("song" + i, true));
        var id = store.capture("s", "music", "1.1", rows);
        rows.clear();
        var evidence = store.lookup("s", id);
        assertEquals(10, evidence.rows().size());
        assertEquals("song9", evidence.rows().get(9).title());
        assertThrows(UnsupportedOperationException.class, () -> evidence.rows().clear());
    }
    @Test void invalidEmptyAndDisabledCannotIssueIdentifiers() {
        var off = new AiSearchSnapshots(false, 2, 10, clock::get);
        assertNull(off.capture("s", "music", "1.1", List.of(row("song", false))));
        assertNull(store.capture("s", " ", "1.1", List.of(row("song", false))));
        assertNull(store.capture("s", "x".repeat(201), "1.1", List.of(row("song", false))));
        assertNull(store.capture("s", "music", "1.2", List.of(row("song", false))));
        assertNull(store.capture("s", "music", "1.2", List.of(ranked("original", "ORIGINAL", null))));
        assertNull(store.capture("s", "music", "1.1", List.of()));
        assertNull(store.lookup("s", "x".repeat(36)));
    }
    @Test void boundedEvidenceNeverTruncatesUrlIntoDifferentAddress() {
        var longUrl = new SearchResult("Bad", "https://example.com/" + "x".repeat(2050), "music", 1,
                null, null, true, false, List.of(), List.of());
        var longText = new SearchResult("A".repeat(500), "https://example.org/music", "B".repeat(3000), 2,
                null, null, true, false, List.of(), List.of());
        var id = store.capture("s", "music", "1.1", List.of(longUrl, longText));
        var rows = store.lookup("s", id).rows();
        assertEquals(1, rows.size());
        assertEquals("https://example.org/music", rows.get(0).url());
        assertEquals(400, rows.get(0).title().length());
        assertEquals(2000, rows.get(0).description().length());
    }
}
