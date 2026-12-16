package com.example.moogle.controller;

import com.example.moogle.SearchSettings;
import com.example.moogle.service.KeywordService;
import com.example.moogle.service.RelatedKeywordService;
import com.example.moogle.service.SearchHistoryService;
import com.example.moogle.service.TagService;
import com.example.moogle.service.Ranker;
import com.example.moogle.service.SiteRanker;
import com.example.moogle.service.TavilySearchService;
import com.example.moogle.service.WebCrawler;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.text.Normalizer;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class SearchController {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final int SUGGESTION_LIMIT = 8;

    private final TavilySearchService tavilySearchService;
    private final Optional<Ranker> ranker;
    private final boolean tavilyConfigured;
    private final SearchHistoryService searchHistory;
    private final RelatedKeywordService relatedKeywords = new RelatedKeywordService();
    private final JsonMapper keywordJson = JsonMapper.builder().build();

    public SearchController(TavilySearchService tavilySearchService,
                            Optional<KeywordService> keywords, Optional<WebCrawler> crawler,
                            Optional<SiteRanker> siteRanker, TagService tagService,
                            SearchHistoryService searchHistory, SearchSettings settings,
                            @Value("${tavily.enabled:false}") boolean enabled,
                            @Value("${tavily.apiKey:}") String apiKey) {
        this.tavilySearchService = tavilySearchService;
        this.searchHistory = searchHistory;
        this.tavilyConfigured = enabled && !apiKey.isBlank();
        this.ranker = keywords.flatMap(keywordService -> crawler.flatMap(webCrawler ->
                siteRanker.map(site -> new Ranker(tavilySearchService, keywordService, webCrawler, site, tagService, settings, searchHistory))));
    }

    @GetMapping("/api/search")
    public Map<String, String> search(@RequestParam("q") String q) {
        if (q == null || q.trim().isEmpty()) {
            return new LinkedHashMap<>();
        }
        return tavilySearchService.search(q.trim());
    }

    @GetMapping("/api/search/suggestions")
    public ResponseEntity<?> suggestions(@RequestParam(value = "q", required = false) String q) {
        String query = q == null ? "" : q.trim();
        if (!validQuery(query)) {
            return invalidQuery();
        }
        List<String> history = searchHistory.suggestions(query, SUGGESTION_LIMIT);
        var seen = new HashSet<String>();
        seen.add(normalizeSuggestion(query));
        history.forEach(term -> seen.add(normalizeSuggestion(term)));
        List<String> related = KeywordService.RELATED_SEARCH_SUFFIXES.stream()
                .map(suffix -> query + " " + suffix)
                .filter(SearchController::validQuery)
                .filter(term -> seen.add(normalizeSuggestion(term)))
                .limit(SUGGESTION_LIMIT - history.size())
                .toList();
        return ResponseEntity.ok(Map.of("history", history, "related", related));
    }

    @GetMapping("/api/search/ranked")
    public ResponseEntity<?> ranked(@RequestParam(value = "q", required = false) String q,
                                    @RequestParam(value = "version", required = false) String version, HttpServletRequest request) {
        String query = q == null ? "" : q.trim();
        try {
            if (!validQuery(query)) {
                return invalidQuery();
            }
            if (!tavilyConfigured || ranker.isEmpty()) {
                return error(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_UNAVAILABLE", "排名搜尋目前無法使用。");
            }

            Ranker service = ranker.orElseThrow();
            if ("1.2".equals(version)) {
                return rankedV12(service, query, request);
            }
            var results = service.rank(query);
            searchHistory.record(query);
            return ResponseEntity.ok(results);
        } catch (Ranker.UpstreamFailure failure) {
            if (failure.status() == HttpStatus.SERVICE_UNAVAILABLE) {
                return error(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_UNAVAILABLE", "排名搜尋目前無法使用。");
            }
            if (failure.status() == HttpStatus.GATEWAY_TIMEOUT || isTimeout(failure)) {
                return error(HttpStatus.GATEWAY_TIMEOUT, "SEARCH_TIMEOUT", "搜尋逾時，請稍後再試。");
            }
            return error(HttpStatus.BAD_GATEWAY, "SEARCH_FAILED", "搜尋失敗，請稍後再試。");
        } catch (RuntimeException failure) {
            return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "搜尋失敗，請稍後再試。");
        } finally {
            if ("1.2".equals(version)) RankedSearchCompletionFilter.responseReady(request);
        }
    }

    private ResponseEntity<?> rankedV12(Ranker service, String query, HttpServletRequest request) {
        var results = service.rankV12(query,
                completion -> RankedSearchCompletionFilter.onCompletion(request, completion));
        var response = ResponseEntity.ok();
        if (!results.isEmpty()) {
            long started = System.nanoTime();
            try {
                var terms = relatedKeywords.extract(query, results);
                if (!terms.isEmpty()) {
                    String encoded = Base64.getUrlEncoder().withoutPadding()
                            .encodeToString(keywordJson.writeValueAsBytes(terms));
                    response.header("X-Moogle-Related-Keywords", encoded);
                }
            } catch (RuntimeException ignored) {
                // Recommendations are optional. Keep the ranked response available.
            } finally {
                RankedSearchCompletionFilter.relatedKeywordsElapsed(System.nanoTime() - started);
            }
        }
        return response.body(results);
    }


    private static boolean validQuery(String query) {
        return !query.isEmpty() && query.codePointCount(0, query.length()) <= 200 && !WHITESPACE.matcher(query).matches();
    }

    private static String normalizeSuggestion(String query) {
        String normalized = Normalizer.normalize(query, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return WHITESPACE.matcher(normalized).replaceAll(" ").trim();
    }

    private static ResponseEntity<Map<String, String>> invalidQuery() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "請輸入 1 至 200 個字元的搜尋字詞。");
    }

    private static boolean isTimeout(Throwable failure) {
        for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException
                    || cause instanceof TimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }
}
