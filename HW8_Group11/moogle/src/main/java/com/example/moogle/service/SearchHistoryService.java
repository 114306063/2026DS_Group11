package com.example.moogle.service;

import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class SearchHistoryService {
    private static final int MAX_DISTINCT_QUERIES = 500;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Comparator<Map.Entry<String, HistoryEntry>> SUGGESTION_ORDER =
            Comparator.<Map.Entry<String, HistoryEntry>>comparingLong(entry -> entry.getValue().count())
                    .reversed()
                    .thenComparing(Map.Entry::getKey);

    private final Map<String, HistoryEntry> history = new HashMap<>();

    public synchronized void record(String query) {
        String key = normalize(query);
        if (key.isEmpty()) {
            return;
        }

        HistoryEntry existing = history.get(key);
        if (existing != null) {
            history.put(key, new HistoryEntry(existing.displayText(), existing.count() + 1));
        } else if (history.size() < MAX_DISTINCT_QUERIES) {
            history.put(key, new HistoryEntry(query, 1));
        }
    }

    public synchronized List<String> suggestions(String query, int limit) {
        String key = normalize(query);
        if (key.isEmpty() || limit <= 0) {
            return List.of();
        }

        return history.entrySet().stream()
                .filter(entry -> !entry.getKey().equals(key) && entry.getKey().contains(key))
                .sorted(SUGGESTION_ORDER)
                .limit(limit)
                .map(entry -> entry.getValue().displayText())
                .toList();
    }

    private static String normalize(String query) {
        if (query == null) {
            return "";
        }
        String normalized = Normalizer.normalize(query, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return WHITESPACE.matcher(normalized).replaceAll(" ").trim();
    }

    private record HistoryEntry(String displayText, long count) {}
}
