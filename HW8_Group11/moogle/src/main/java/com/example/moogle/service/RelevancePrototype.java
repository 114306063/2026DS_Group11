package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankingKeywords;
import com.example.moogle.model.WebPage;

import java.text.Normalizer;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 離線比較 v1.2 契約與非負候選公式。呼叫端提供由原始查詢產生的詞組與 token。 */
public final class RelevancePrototype {
    private static final int TITLE_FACTOR = 3;
    private static final int MATCH_CAP = 5;
    private static final int PHRASE_WEIGHT = 2;
    private static final double MUSIC_SCALE = 20.0;
    private static final double CONTRACT_QUERY_WEIGHT = 0.70;
    private static final double CANDIDATE_QUERY_WEIGHT = 0.75;
    private static final double PHRASE_SHARE = 0.40;
    private static final double FREQUENCY_SHARE = 0.20;
    private static final double BODY_EVIDENCE = 0.65;
    private static final double FREQUENCY_K = 2.0;
    private static final double NO_QUERY_FACTOR = 0.10;
    private static final double SCORE_SCALE = 100.0;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern EAST_ASIAN = Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}]");
    private static final Pattern ASCII_WORD = Pattern.compile("[a-z0-9_]");
    private static final RankingKeywords EMPTY = new RankingKeywords(null, null, null);

    public enum Policy {
        CONTRACT_V12, CANDIDATE, CANDIDATE_WITH_NO_QUERY_PENALTY
    }

    private final PageRanker legacy = new PageRanker();

    /** 同時保留舊頁分，供既有 SiteRanker 將顯示分與排序相關度分開聚合。 */
    public PageRelevance scorePage(WebPage page, List<Keyword> legacyKeywords, RankingKeywords keywords, Policy policy) {
        double legacyScore = page == null || legacyKeywords == null ? 0 : legacy.calculateScore(page,
                legacyKeywords.stream().filter(k -> k != null && k.keyword() != null).toList());
        return scoreText(page == null ? null : page.title(), page == null ? null : page.bodyText(),
                keywords, policy, legacyScore);
    }

    PageRelevance scoreText(String title, String body, RankingKeywords keywords, Policy policy, Double legacyScore) {
        RankingKeywords terms = keywords == null ? EMPTY : keywords;
        String normalizedTitle = normalize(title);
        String normalizedBody = normalize(body);
        List<String> phrases = normalizedTerms(terms.queryPhrases()).stream()
                .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
                .toList();
        List<String> tokens = normalizedTerms(terms.queryTokens());
        boolean contract = policy == Policy.CONTRACT_V12;
        double query = contract
                ? contractQuery(normalizedTitle, normalizedBody, phrases, tokens)
                : candidateQuery(normalizedTitle, normalizedBody, phrases, tokens);

        var core = new HashSet<>(phrases);
        core.addAll(tokens);
        var countedMusic = new HashSet<String>();
        double rawMusic = 0;
        boolean musicMatched = false;
        for (Keyword keyword : terms.musicTerms()) {
            String term = normalize(keyword.keyword());
            if (term.isEmpty() || keyword.weight() == 0 || (!contract && core.contains(term))
                    || !countedMusic.add(term)) {
                continue;
            }
            Pattern pattern = literal(term);
            int hits = TITLE_FACTOR * count(pattern, normalizedTitle, MATCH_CAP, null, false)
                    + count(pattern, normalizedBody, MATCH_CAP, null, false);
            rawMusic += (double) keyword.weight() * hits;
            musicMatched |= hits > 0;
        }

        double music = rawMusic / (MUSIC_SCALE + Math.abs(rawMusic));
        double queryWeight = contract ? CONTRACT_QUERY_WEIGHT : CANDIDATE_QUERY_WEIGHT;
        if (!contract) {
            music = Math.max(0, music);
        }
        double score = SCORE_SCALE * (queryWeight * query + (1 - queryWeight) * music);
        if (query == 0 && policy == Policy.CANDIDATE_WITH_NO_QUERY_PENALTY) {
            score *= NO_QUERY_FACTOR;
        }
        return new PageRelevance(legacyScore, query, music, score, query > 0, query > 0 || musicMatched);
    }

    private static double contractQuery(String title, String body, List<String> phrases, List<String> tokens) {
        double denominator = (TITLE_FACTOR + 1.0) * (PHRASE_WEIGHT * (double) phrases.size() + tokens.size());
        return denominator == 0 ? 0 : (TITLE_FACTOR * fieldHits(title, phrases, tokens)
                + fieldHits(body, phrases, tokens)) / denominator;
    }

    private static double fieldHits(String text, List<String> phrases, List<String> tokens) {
        BitSet occupied = new BitSet();
        double hits = 0;
        for (String phrase : phrases) {
            if (count(literal(phrase), text, Integer.MAX_VALUE, occupied, true) > 0) {
                hits += PHRASE_WEIGHT;
            }
        }
        for (String token : tokens) {
            hits += count(literal(token), text, 1, occupied, false);
        }
        return hits;
    }

    private static double candidateQuery(String title, String body, List<String> phrases, List<String> tokens) {
        List<String> coverageTerms = tokens.isEmpty() ? phrases : tokens;
        if (coverageTerms.isEmpty()) {
            return 0;
        }
        double phraseEvidence = 0;
        for (String phrase : phrases) {
            Pattern pattern = literal(phrase);
            phraseEvidence = Math.max(phraseEvidence, evidence(count(pattern, title, 1, null, false),
                    count(pattern, body, 1, null, false)));
        }
        double coverage = 0;
        double frequency = 0;
        for (String term : coverageTerms) {
            Pattern pattern = literal(term);
            int titleHits = count(pattern, title, MATCH_CAP, null, false);
            int bodyHits = count(pattern, body, MATCH_CAP, null, false);
            coverage += evidence(titleHits, bodyHits);
            frequency += Math.max(saturate(titleHits), BODY_EVIDENCE * saturate(bodyHits));
        }
        double phraseShare = phrases.isEmpty() ? 0 : PHRASE_SHARE;
        return phraseShare * phraseEvidence + ((1 - phraseShare - FREQUENCY_SHARE) * coverage
                + FREQUENCY_SHARE * frequency) / coverageTerms.size();
    }

    private static double evidence(int titleHits, int bodyHits) {
        return titleHits > 0 ? 1 : bodyHits > 0 ? BODY_EVIDENCE : 0;
    }

    private static double saturate(int count) {
        // 將截斷後的有理函數重新縮放，使五次命中達到 1。
        return (count / (count + FREQUENCY_K)) / (MATCH_CAP / (MATCH_CAP + FREQUENCY_K));
    }

    private static List<String> normalizedTerms(List<String> terms) {
        return terms.stream().map(RelevancePrototype::normalize).filter(term -> !term.isEmpty()).distinct().toList();
    }

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return WHITESPACE.matcher(normalized).replaceAll(" ").trim();
    }

    private static Pattern literal(String term) {
        String literal = Pattern.quote(term);
        if (EAST_ASIAN.matcher(term).find() || !ASCII_WORD.matcher(term).find()) {
            return Pattern.compile(literal);
        }
        return Pattern.compile("(?<![a-z0-9_])" + literal + "(?![a-z0-9_])");
    }

    private static int count(Pattern pattern, String text, int limit, BitSet occupied, boolean mark) {
        var matcher = pattern.matcher(text);
        int count = 0;
        int start = 0;
        while (count < limit && matcher.find(start)) {
            int blocked = occupied == null ? -1 : occupied.nextSetBit(matcher.start());
            if (blocked >= 0 && blocked < matcher.end()) {
                start = occupied.nextClearBit(blocked);
                continue;
            }
            count++;
            if (mark) {
                occupied.set(matcher.start(), matcher.end());
            }
            start = matcher.end();
        }
        return count;
    }
}
