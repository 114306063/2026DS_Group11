package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Service
public class KeywordService {
    private static final String RESOURCE = "/data/music_keywords.csv";
    private static final String HEADER = "keyword,category,weight";
    private static final int CORE_WEIGHT = 5;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Set<String> CATEGORIES = Set.of(
            "music_specific", "music_general", "music_context", "music_platform",
            "weak_music_signal", "non_music_context", "non_music_specific");

    // B owns this data; E owns suggestion composition and the HTTP API.
    public static final List<String> RELATED_SEARCH_SUFFIXES = List.of(
            "歌詞", "專輯", "歌手", "演唱會", "MV", "吉他譜");

    private final Supplier<InputStream> resource;

    public KeywordService() {
        this(() -> KeywordService.class.getResourceAsStream(RESOURCE));
    }

    // Test seam: production always uses the canonical classpath resource.
    KeywordService(Supplier<InputStream> resource) {
        this.resource = resource;
    }

    public List<Keyword> getKeywords(String query) {
        String normalizedQuery = normalize(query == null ? "" : query);
        if (normalizedQuery.isEmpty()) {
            throw new IllegalArgumentException("Query must not be blank");
        }
        Map<String, Keyword> keywords = loadKeywords();
        addCore(keywords, normalizedQuery);
        for (String term : normalizedQuery.split(" ")) {
            addCore(keywords, term);
        }
        return List.copyOf(keywords.values());
    }

    private Map<String, Keyword> loadKeywords() {
        InputStream stream = resource.get();
        if (stream == null) {
            throw new IllegalStateException("Missing keyword resource: " + RESOURCE);
        }
        Map<String, Keyword> keywords = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream,
                StandardCharsets.UTF_8.newDecoder()))) {
            String line = reader.readLine();
            if (line != null && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            if (!HEADER.equals(line)) {
                throw invalid(1, "expected header " + HEADER);
            }
            int number = 1;
            while ((line = reader.readLine()) != null) {
                number++;
                if (normalize(line).isEmpty()) {
                    continue;
                }
                if (line.indexOf('"') >= 0) {
                    throw invalid(number, "quoted CSV is not supported");
                }
                String[] columns = line.split(",", -1);
                if (columns.length != 3) {
                    throw invalid(number, "expected three columns");
                }
                String term = normalize(columns[0]);
                String category = columns[1].trim();
                if (term.isEmpty() || !CATEGORIES.contains(category)) {
                    throw invalid(number, "empty keyword or unknown category");
                }
                int weight;
                try {
                    weight = Integer.parseInt(columns[2].trim());
                } catch (NumberFormatException exception) {
                    throw invalid(number, "weight must be an integer");
                }
                if (weight < -4 || weight > 4) {
                    throw invalid(number, "weight outside -4..4");
                }
                if (keywords.putIfAbsent(term, new Keyword(term, category, weight)) != null) {
                    throw invalid(number, "duplicate normalized keyword");
                }
            }
            if (keywords.isEmpty()) {
                throw invalid(1, "no keyword data");
            }
            return keywords;
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read keyword resource: " + RESOURCE, exception);
        }
    }

    private static IllegalStateException invalid(int line, String reason) {
        return new IllegalStateException("Invalid " + RESOURCE + " at line " + line + ": " + reason);
    }

    private static void addCore(Map<String, Keyword> keywords, String term) {
        keywords.put(term, new Keyword(term, "core", CORE_WEIGHT));
    }

    private static String normalize(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return WHITESPACE.matcher(normalized).replaceAll(" ").trim();
    }
}
