package com.example.moogle.ai;

import com.example.moogle.ai.AiOverviewModels.SearchInput;
import com.example.moogle.model.RankedSearchResult;
import com.example.moogle.model.SearchResult;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Bounded, ephemeral evidence from actual ranked HTTP responses, not client data. */
@Component
public final class AiSearchSnapshots {
    public static final String HEADER = "X-Moogle-AI-Search-Id";
    private static final int CAPACITY = 128;
    private static final long TTL = TimeUnit.MINUTES.toNanos(10);
    record Evidence(String query, String version, List<SearchInput> rows) {
        Evidence { rows = List.copyOf(rows); }
    }
    private record Entry(String sessionId, Evidence evidence, long created) {}
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, .75f, true);
    private final boolean enabled;
    private final int capacity;
    private final long ttlNanos;
    private final LongSupplier clock;

    public AiSearchSnapshots() {
        this(Boolean.parseBoolean(System.getenv().getOrDefault("MOOGLE_AI_ENABLED", "false")),
                CAPACITY, TTL, System::nanoTime);
    }

    AiSearchSnapshots(boolean enabled, int capacity, long ttlNanos, LongSupplier clock) {
        if (capacity < 1 || ttlNanos < 1) throw new IllegalArgumentException("Invalid snapshot limits");
        this.enabled = enabled;
        this.capacity = capacity;
        this.ttlNanos = ttlNanos;
        this.clock = clock;
    }

    boolean enabled() { return enabled; }

    synchronized String capture(String sessionId, String query, String version, List<?> results) {
        if (!enabled || sessionId == null || sessionId.isBlank() || query == null || query.isBlank()
                || query.codePointCount(0, query.length()) > 200 || results == null
                || !("1.1".equals(version) || "1.2".equals(version))) return null;
        var rows = new ArrayList<SearchInput>();
        // Bounded ranked window for AI source selection only; ordinary ranking is unchanged.
        for (int i = 0; i < Math.min(AiOverviewService.MAX_INPUT_RESULTS, results.size()); i++) {
            SearchResult row;
            if ("1.2".equals(version) && results.get(i) instanceof RankedSearchResult ranked) {
                // ORIGINAL lacks a valid relevance score; skip for AI only. WEB zero/negative
                // scores remain valid. All descriptions are search snippets, not full page text.
                if (!("WEB".equals(ranked.rankSource()) || "SUMMARY".equals(ranked.rankSource()))) continue;
                row = ranked.candidate();
            } else if ("1.1".equals(version) && results.get(i) instanceof SearchResult legacy) {
                row = legacy; // Legacy unscored snippets may still be useful.
            } else continue;
            if (row == null || row.url() == null || row.url().length() > 2048) continue;
            rows.add(new SearchInput(limit(row.title(), 400), row.url(), limit(row.description(), 2000)));
        }
        if (AiOverviewService.selectSources(rows).isEmpty()) return null;
        long now = clock.getAsLong();
        entries.values().removeIf(entry -> now - entry.created() >= ttlNanos);
        String id = UUID.randomUUID().toString();
        entries.put(id, new Entry(sessionId, new Evidence(query, version, rows), now));
        while (entries.size() > capacity) entries.remove(entries.keySet().iterator().next());
        return id;
    }

    synchronized Evidence lookup(String sessionId, String id) {
        if (!enabled || sessionId == null || id == null || id.length() != 36) return null;
        Entry entry = entries.get(id);
        if (entry == null) return null;
        if (clock.getAsLong() - entry.created() >= ttlNanos) {
            entries.remove(id);
            return null;
        }
        return entry.sessionId().equals(sessionId) ? entry.evidence() : null;
    }

    private static String limit(String value, int max) {
        if (value == null) return "";
        if (value.length() <= max) return value;
        int end = max;
        if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end);
    }
}
