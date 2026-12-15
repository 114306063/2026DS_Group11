package com.example.moogle.service;

import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.RankedSearchResult;

import java.text.Normalizer;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

final class RankedSearchCache {

    private static final int CAPACITY = 100;
    private static final long TTL_NANOS = Duration.ofSeconds(600).toNanos();
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private final LongSupplier nanoTime;
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(CAPACITY, 0.75f, true);

    RankedSearchCache(LongSupplier nanoTime) {
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    synchronized Optional<List<RankedSearchResult>> get(Key key) {
        Entry entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (expired(entry, nanoTime.getAsLong())) {
            entries.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry.results());
    }

    /** Call when a search completes. Failed or interrupted work must never replace a cached success. */
    synchronized void store(Key key, int httpStatus, boolean cancelled, CrawlBatch crawlBatch,
                            List<RankedSearchResult> results) {
        if (httpStatus != 200 || cancelled || crawlBatch.deadlineExceeded() || crawlBatch.capacityRejected()) {
            return;
        }

        long completedAt = nanoTime.getAsLong();
        entries.values().removeIf(entry -> expired(entry, completedAt));
        entries.put(key, new Entry(List.copyOf(results), completedAt));
        if (entries.size() > CAPACITY) {
            var oldest = entries.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    private static boolean expired(Entry entry, long now) {
        return now - entry.completedAt() >= TTL_NANOS;
    }

    private static String normalize(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return WHITESPACE.matcher(normalized).replaceAll(" ").trim();
    }

    record Key(String rankingVersion, String scoringSettingsVersion, String originalQuery, String searchQuery) {
        Key {
            Objects.requireNonNull(rankingVersion, "rankingVersion");
            Objects.requireNonNull(scoringSettingsVersion, "scoringSettingsVersion");
            originalQuery = normalize(originalQuery);
            searchQuery = normalize(searchQuery);
        }
    }

    private record Entry(List<RankedSearchResult> results, long completedAt) {}
}
