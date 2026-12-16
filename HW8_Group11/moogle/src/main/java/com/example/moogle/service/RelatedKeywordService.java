package com.example.moogle.service;

import com.example.moogle.model.RankedSearchResult;
import java.net.URI;
import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.regex.Pattern;

/** Stage 4: deterministic, bounded extraction from the final ranked results. */
public final class RelatedKeywordService {
    private static final int SITE_LIMIT = 5, TEXT_LIMIT = 6000, MAX_TERMS = 8;
    private static final Pattern WORD = Pattern.compile("[\\p{IsLatin}]+(?:['’-][\\p{IsLatin}]+)*");
    private static final Pattern NAME = Pattern.compile("(?<![\\p{L}])(?:[\\p{Lu}][\\p{IsLatin}'’-]+)(?: +(?:[\\p{Lu}][\\p{IsLatin}'’-]+)){1,3}(?![\\p{L}])");
    private static final Pattern EAST = Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}]+");
    private static final Pattern QUOTED = Pattern.compile("[《〈「『“\"]([^》〉」』”\"\\r\\n]{2,60})[》〉」』”\"]");
    private static final Set<String> STOP = Set.copyOf(Arrays.asList(("a an the of by for to in on at with from and or as is are was were be been being it its this that these those their they he she his her you your we our i my who what which when where how do does did has have had will would can could may about into over after before more most also first one two all new other not no than then there here up out music musical song songs band bands album albums artist artists singer singers lyrics official website page content read search results home menu login sign click subscribe privacy copyright cite citation citations note reference references bibliography retrieved archived loading information guide introduction profile history biography wikipedia facebook youtube instagram english video videos online http https www com org net pdf download free news best top list 的 了 在 是 和 與 与 及 有 為 为 將 将 這 这 那 個 个 也 都 不 等 以及 相關 相关 音樂 音乐 歌曲 樂團 乐团 歌手 專輯 专辑 歌詞 歌词 網站 网站 首頁 首页 內容 内容 搜尋 搜索 介紹 介绍 入門 入门 資料 资料 維基百科 百度百科 音楽 楽曲 歌詞 について する した です ます こと もの から まで ある いる など 음악 노래 가사 앨범").split(" ")));

    /** Input is already sorted by E. No I/O, no re-ranking, no model calls. */
    public List<String> extract(String query, List<RankedSearchResult> ranked) {
        return extract(query, ranked, Map.of(), MAX_TERMS);
    }

    /** Optional server-owned root text, keyed by the exact ranked candidate URL. */
    public List<String> extract(String query, List<RankedSearchResult> ranked,
                                Map<String, String> rootTextByUrl, int limit) {
        if (query == null || query.isBlank() || ranked == null || limit <= 0) return List.of();
        int k = Math.min(limit, MAX_TERMS);
        String normalizedQuery = normalize(query);
        Set<String> excluded = new HashSet<>(Arrays.asList(normalizedQuery.split("[^\\p{L}\\p{N}]+")));
        excluded.add(normalizedQuery);
        Map<String, Stat> totals = new HashMap<>();
        Set<String> hosts = new HashSet<>();
        for (int i = 0; i < Math.min(SITE_LIMIT, ranked.size()); i++) {
            RankedSearchResult result = ranked.get(i);
            if (result == null || result.candidate() == null) continue;
            var candidate = result.candidate();
            String host = host(candidate.url());
            if (host == null || !hosts.add(host)) continue;
            Map<String, Occurrence> title = terms(candidate.title(), excluded, normalizedQuery);
            String root = rootTextByUrl == null ? null : rootTextByUrl.get(candidate.url());
            String body = root != null && !root.isBlank() ? root : candidate.description();
            Map<String, Occurrence> content = terms(body, excluded, normalizedQuery);
            Set<String> union = new HashSet<>(title.keySet());
            union.addAll(content.keySet());
            double rankWeight = (5.0 - i) / 5.0;
            for (String key : union) {
                Occurrence t = title.get(key), b = content.get(key);
                Stat stat = totals.computeIfAbsent(key, ignored -> new Stat());
                stat.score += rankWeight * ((t == null ? 0 : 3) + (b == null ? 0 : Math.min(b.count, 5)));
                stat.sites++;
                String label = t != null ? t.label : b.label;
                if (stat.label == null) stat.label = label;
            }
        }
        Comparator<Map.Entry<String, Stat>> best = Comparator
                .<Map.Entry<String, Stat>>comparingDouble(e -> score(e.getKey(), e.getValue())).reversed()
                .thenComparing(Comparator.<Map.Entry<String, Stat>>comparingInt(e -> e.getValue().sites).reversed())
                .thenComparing(Map.Entry::getKey);
        PriorityQueue<Map.Entry<String, Stat>> heap = new PriorityQueue<>(k, best.reversed());
        Map<String, Stat> phraseEvidence = new HashMap<>();
        for (var entry : totals.entrySet()) {
            String key = entry.getKey();
            if (!key.contains(" ")) continue;
            for (String word : key.split(" ")) {
                Stat previous = phraseEvidence.get(word);
                if (previous == null
                        || entry.getValue().sites > previous.sites
                        || (entry.getValue().sites == previous.sites
                        && entry.getValue().score > previous.score)) {
                    phraseEvidence.put(word, entry.getValue());
                }
            }
        }
        for (var entry : totals.entrySet()) {
            String key = entry.getKey();
            Stat phrase = phraseEvidence.get(key);
            Stat term = entry.getValue();
            if (!key.contains(" ") && phrase != null
                    && phrase.sites >= term.sites
                    && phrase.score + 1.5 >= term.score) {
                continue;
            }
            if (heap.size() < k) heap.offer(entry);
            else if (best.compare(entry, heap.peek()) < 0) { heap.poll(); heap.offer(entry); }
        }
        return heap.stream().sorted(best).map(e -> e.getValue().label).toList();
    }

    private static double score(String key, Stat s) {
        // A small phrase bonus favors names/works over isolated common words.
        return s.score + 2.0 * s.sites + (key.contains(" ") ? 1.5 : 0);
    }

    private static Map<String, Occurrence> terms(String raw, Set<String> excluded, String query) {
        Map<String, Occurrence> result = new HashMap<>();
        if (raw == null || raw.isBlank()) return result;
        int endOffset = Math.min(TEXT_LIMIT, raw.length());
        if (endOffset < raw.length() && Character.isHighSurrogate(raw.charAt(endOffset - 1))) endOffset--;
        String text = Normalizer.normalize(raw.substring(0, endOffset), Normalizer.Form.NFKC)
                .replaceAll("(?is)<[^>]*>", " ").replaceAll("(?i)https?://\\S+", " ");
        // Count quoted names and capitalized phrases; avoid counting the same phrase twice at one position.
        Set<String> phrasePositions = new HashSet<>();
        for (Pattern pattern : List.of(QUOTED, NAME)) {
            var matcher = pattern.matcher(text);
            while (matcher.find()) {
                int group = pattern == QUOTED ? 1 : 0;
                String label = matcher.group(group).strip();
                if (pattern == NAME) {
                    // Remove a query token at either edge of an otherwise useful name.
                    String[] parts = label.split(" +");
                    int left = 0, right = parts.length;
                    while (left < right && excluded.contains(normalize(parts[left]))) left++;
                    while (right > left && excluded.contains(normalize(parts[right - 1]))) right--;
                    if (right - left < 2) continue;
                    label = String.join(" ", Arrays.copyOfRange(parts, left, right));
                }
                String position = matcher.start(group) + ":" + normalize(label);
                if (phrasePositions.add(position)) add(result, label, excluded, query);
            }
        }
        var words = WORD.matcher(text);
        while (words.find()) add(result, words.group(), excluded, query);
        var east = EAST.matcher(text);
        while (east.find()) {
            String run = east.group();
            Locale locale = run.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HIRAGANA
                    || Character.UnicodeScript.of(c) == Character.UnicodeScript.KATAKANA) ? Locale.JAPANESE : Locale.CHINESE;
            BreakIterator iterator = BreakIterator.getWordInstance(locale);
            iterator.setText(run);
            for (int start = iterator.first(), end = iterator.next(); end != BreakIterator.DONE; start = end, end = iterator.next()) {
                add(result, run.substring(start, end), excluded, query);
            }
        }
        return result;
    }

    private static void add(Map<String, Occurrence> terms, String label, Set<String> excluded, String query) {
        String key = normalize(label);
        int length = key.codePointCount(0, key.length());
        if (length < 2 || length > 60 || excluded.contains(key) || STOP.contains(key)
                || !key.codePoints().anyMatch(Character::isLetter)) return;
        if (EAST.matcher(key).matches() && (length > 12 || query.contains(key))) return;
        String[] words = key.split(" ");
        if (words.length > 1
                && Arrays.stream(words).distinct().count() == 1) {
            return;
        }
        if (words.length > 6 || STOP.contains(words[0]) || STOP.contains(words[words.length - 1])) return;
        // Disallow controls, URLs, punctuation-only phrases and embedded markup in the suggestions.
        if (!key.matches("[\\p{L}\\p{M}\\p{N} '’-]+")) return;
        terms.compute(key, (ignored, old) -> old == null ? new Occurrence(label.strip(), 1)
                : new Occurrence(old.label, old.count + 1));
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ").strip();
    }

    private static String host(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (host == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) return null;
            return host.toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
        } catch (RuntimeException ignored) { return null; }
    }

    private record Occurrence(String label, int count) {}
    private static final class Stat { double score; int sites; String label; }
}
