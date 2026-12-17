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
import com.example.moogle.model.QueryPlan;
import com.example.moogle.model.RankingKeywords;
import java.util.LinkedHashSet;

@Service
public class KeywordService {
    private static final String RESOURCE = "/data/music_keywords.csv";
    private static final String HEADER = "keyword,category,weight";
    private static final int CORE_WEIGHT = 5;
    private static final int MAX_EXPANDED_QUERY_LENGTH = 200;

// Version 1: conservative, deterministic expansion rules.
private static final Map<String, String> QUERY_EXPANSIONS =
        Map.ofEntries(
                Map.entry("queen", "music band"),
                Map.entry("lemon", "song music"),
                Map.entry("五月天", "樂團 歌曲"),
                Map.entry("mayday", "music band"),
                Map.entry("the beatles", "music band"),
                Map.entry("beatles", "music band"),
                Map.entry("oasis", "music band"),
                Map.entry("blur", "music band"),
                Map.entry("journey", "music band"),
                Map.entry("eagles", "music band"),
                Map.entry("coldplay", "music band"),
                Map.entry("rainbow", "music band"),
                Map.entry("america", "folk rock band"),
                Map.entry("boston", "rock band"),
                Map.entry("chicago", "rock band"),
                Map.entry("cream", "rock band"),
                Map.entry("europe", "rock band"),
                Map.entry("genesis", "progressive rock band"),
                Map.entry("kiss", "rock band"),
                Map.entry("muse", "rock band"),
                Map.entry("the national", "indie rock band"),
                Map.entry("the police", "rock band"),
                Map.entry("tool", "rock band"),
                Map.entry("yes", "progressive rock band"),
                Map.entry("aqua", "Danish pop group music"),
                Map.entry("bush", "British rock band"),
                Map.entry("garbage", "alternative rock band"),
                Map.entry("hole", "alternative rock band"),
                Map.entry("keane", "British rock band"),
                Map.entry("live", "American rock band"),
                Map.entry("placebo", "British rock band"),
                Map.entry("pulp", "Britpop band"),
                Map.entry("suede", "Britpop band"),
                Map.entry("texas", "Scottish pop rock band"),
                Map.entry("travis", "Scottish rock band"),
                Map.entry("clocks", "Coldplay song"),
                Map.entry("complicated", "Avril Lavigne song"),
                Map.entry("in the end", "Linkin Park song"),
                Map.entry("iris", "Goo Goo Dolls song"),
                Map.entry("numb", "Linkin Park song"),
                Map.entry("yellow", "Coldplay song"),
                Map.entry("信", "蘇見信 歌手"),
                Map.entry("無印良品", "光良 品冠 歌曲"),
                Map.entry("无印良品", "光良 品冠 歌曲"),
                Map.entry("童話", "光良 歌曲"),
                Map.entry("童话", "光良 歌曲"),
                Map.entry("動力火車", "演唱組合 歌曲"),
                Map.entry("动力火车", "演唱组合 歌曲"),
                Map.entry("草東沒有派對", "樂團 歌曲"),
                Map.entry("伍佰", "China Blue 歌手"),
                Map.entry("小虎隊", "台灣 演唱組合 歌曲"),
                Map.entry("小虎队", "台湾 演唱组合 歌曲"),
                Map.entry("紅孩兒", "台灣 演唱組合 歌曲"),
                Map.entry("红孩儿", "台湾 演唱组合 歌曲"),
                Map.entry("黑豹", "中國 搖滾樂隊 歌曲"),
                Map.entry("唐朝", "中國 搖滾樂隊 歌曲"),
                Map.entry("零點", "中國 零點樂隊 歌曲"),
                Map.entry("零点", "中国 零点乐队 歌曲"),
                Map.entry("挪威的森林", "伍佰 歌曲"),
                Map.entry("告五人", "樂團 歌曲")
        );
// Artist alias rules, version 1.
// Used only for upstream query expansion.
private static final Map<String, String> ARTIST_ALIASES =
        Map.ofEntries(
                Map.entry("周杰倫", "Jay Chou 音樂"),
                Map.entry("周杰伦", "周杰倫 Jay Chou 音樂"),
                Map.entry("jay chou", "周杰倫 music"),

                Map.entry("少女時代", "SNSD 音樂"),
                Map.entry("少女时代", "少女時代 SNSD 音樂"),
                Map.entry("snsd", "Girls' Generation music"),
                Map.entry("girls' generation", "SNSD music"),
                Map.entry("소녀시대", "SNSD music"),

                Map.entry("bts", "防彈少年團 music"),
                Map.entry("防彈少年團", "BTS 音樂"),
                Map.entry("防弹少年团", "防彈少年團 BTS 音樂"),
                Map.entry("방탄소년단", "BTS music"),

                Map.entry("blackpink", "블랙핑크 music"),
                Map.entry("블랙핑크", "BLACKPINK music"),

                Map.entry("宇多田光", "Hikaru Utada 音樂"),
                Map.entry("宇多田ヒカル", "Hikaru Utada music"),
                Map.entry("hikaru utada", "宇多田ヒカル music"),

                Map.entry("林俊傑", "JJ Lin 音樂"),
                Map.entry("林俊杰", "林俊傑 JJ Lin 音樂"),
                Map.entry("jj lin", "林俊傑 music"),

                Map.entry("鄧紫棋", "G.E.M. 音樂"),
                Map.entry("邓紫棋", "鄧紫棋 G.E.M. 音樂"),
                Map.entry("g.e.m.", "鄧紫棋 music")
        );

private static final Pattern ENGLISH_MUSIC_INTENT =
        Pattern.compile(
                "(?<![a-z0-9_])"
                + "(music|bands?|songs?|lyrics|albums?|"
                + "singers?|artists?|concerts?|mv|"
                + "guitar|soundtrack|discography)"
                + "(?![a-z0-9_])"
        );

private static final List<String> OTHER_MUSIC_INTENTS =
        List.of(
                "音樂", "音乐", "樂團", "乐团",
                "樂隊", "乐队", "歌詞", "歌词",
                "歌曲", "專輯", "专辑",
                "演唱會", "演唱会", "歌手",
                "吉他譜", "吉他谱",
                "音楽", "歌詞", "楽曲",
                "음악", "노래", "가사", "앨범"
        );

// Stop-word rules, version 1.
private static final Set<String> STOP_WORDS =
        Set.of(
                "a", "an", "the",
                "of", "by", "for", "to", "in",
                "on", "at", "with", "from",
                "and", "or",
                "what", "which", "who",
                "when", "where", "how",
                "is", "are", "was", "were",
                "do", "does", "did",
                "best",
                "的", "了", "嗎", "吗", "呢"
        );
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

    public QueryPlan planQuery(String originalQuery) {
    String normalizedQuery = requireQuery(originalQuery);

    if (hasMusicIntent(normalizedQuery)) {
        return new QueryPlan(originalQuery, originalQuery);
    }

   String suffix = QUERY_EXPANSIONS.get(normalizedQuery);

if (suffix == null) {
    suffix = ARTIST_ALIASES.get(normalizedQuery);
}

    if (suffix == null) {
        return new QueryPlan(originalQuery, originalQuery);
    }

    String expandedQuery = originalQuery + " " + suffix;

    if (expandedQuery.codePointCount(
            0, expandedQuery.length())
            > MAX_EXPANDED_QUERY_LENGTH) {
        return new QueryPlan(originalQuery, originalQuery);
    }

    return new QueryPlan(originalQuery, expandedQuery);
}

private static boolean hasMusicIntent(String normalizedQuery) {
    if (ENGLISH_MUSIC_INTENT.matcher(normalizedQuery).find()) {
        return true;
    }

    return OTHER_MUSIC_INTENTS.stream()
            .anyMatch(normalizedQuery::contains);
}

private static String requireQuery(String query) {
    String normalizedQuery =
            normalize(query == null ? "" : query);

    if (normalizedQuery.isEmpty()) {
        throw new IllegalArgumentException(
                "Query must not be blank");
    }

    return normalizedQuery;
}
    public RankingKeywords getRankingKeywords(
        String originalQuery) {

    String normalizedQuery = requireQuery(originalQuery);

    String[] words = normalizedQuery.split(" ");

    Set<String> queryTokens = new LinkedHashSet<>();

    for (String word : words) {
        if (!STOP_WORDS.contains(word)) {
            queryTokens.add(word);
        }
    }

    List<String> queryPhrases;

    if (queryTokens.isEmpty()) {
        // Fallback: never lose the entire query signal.
        queryTokens.add(normalizedQuery);
        queryPhrases = List.of();
    } else if (words.length > 1) {
        // Keep complete names such as "The Beatles".
        queryPhrases = List.of(normalizedQuery);
    } else {
        queryPhrases = List.of();
    }

    Map<String, Keyword> musicTerms = loadKeywords();

    // Avoid counting the same normalized term
    // in both query relevance and music relevance.
    musicTerms.remove(normalizedQuery);

    for (String token : queryTokens) {
        musicTerms.remove(token);
    }

    return new RankingKeywords(
            queryPhrases,
            List.copyOf(queryTokens),
            List.copyOf(musicTerms.values())
    );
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
