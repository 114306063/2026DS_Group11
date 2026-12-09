package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import com.example.moogle.model.WebPage;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class PageRanker {
    private static final int TITLE_MULTIPLIER = 3;
    private static final int MAX_MATCHES_PER_FIELD = 5;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern HAN_CHARACTER = Pattern.compile("\\p{IsHan}");
    private static final Pattern ASCII_WORD_CHARACTER = Pattern.compile("[a-z0-9_]");

    public double calculateScore(WebPage page, List<Keyword> keywords) {
        String title = normalize(page.title());
        String body = normalize(page.bodyText());
        double score = 0;

        for (Keyword keyword : keywords) {
            String term = normalize(keyword.keyword());
            if (term.isEmpty()) {
                continue;
            }

            Pattern match = keywordPattern(term);
            int titleMatches = countMatches(match, title);
            int bodyMatches = countMatches(match, body);
            score += (double) keyword.weight() * (TITLE_MULTIPLIER * titleMatches + bodyMatches);
        }
        return score;
    }

    private static String normalize(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return WHITESPACE.matcher(normalized).replaceAll(" ").trim();
    }

    private static Pattern keywordPattern(String term) {
        String literal = Pattern.quote(term);
        if (HAN_CHARACTER.matcher(term).find() || !ASCII_WORD_CHARACTER.matcher(term).find()) {
            return Pattern.compile(literal);
        }
        String wordCharacter = ASCII_WORD_CHARACTER.pattern();
        return Pattern.compile("(?<!" + wordCharacter + ")" + literal + "(?!" + wordCharacter + ")");
    }

    private static int countMatches(Pattern pattern, String text) {
        var matches = pattern.matcher(text);
        int count = 0;
        while (count < MAX_MATCHES_PER_FIELD && matches.find()) {
            count++;
        }
        return count;
    }
}
