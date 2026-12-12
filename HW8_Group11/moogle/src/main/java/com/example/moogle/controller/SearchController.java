package com.example.moogle.controller;

import com.example.moogle.service.KeywordService;
import com.example.moogle.service.PageRanker;
import com.example.moogle.service.Ranker;
import com.example.moogle.service.SiteRanker;
import com.example.moogle.service.TavilySearchService;
import com.example.moogle.service.WebCrawler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

@RestController
public class SearchController {

    private static final Pattern BLANK_QUERY = Pattern.compile("\\s*", Pattern.UNICODE_CHARACTER_CLASS);

    private final TavilySearchService tavilySearchService;
    private final Optional<Ranker> ranker;
    private final boolean tavilyConfigured;

    public SearchController(TavilySearchService tavilySearchService,
                            Optional<KeywordService> keywords, Optional<WebCrawler> crawler,
                            Optional<PageRanker> pageRanker, Optional<SiteRanker> siteRanker,
                            @Value("${tavily.enabled:false}") boolean enabled,
                            @Value("${tavily.apiKey:}") String apiKey) {
        this.tavilySearchService = tavilySearchService;
        this.tavilyConfigured = enabled && !apiKey.isBlank();
        this.ranker = keywords.flatMap(keywordService -> crawler.flatMap(webCrawler ->
                pageRanker.flatMap(page -> siteRanker.map(site ->
                        new Ranker(tavilySearchService, keywordService, webCrawler, page, site)))));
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
        List<String> related = List.of("歌詞", "專輯", "歌手", "演唱會", "MV", "吉他譜").stream()
                .map(suffix -> query + " " + suffix)
                .filter(SearchController::validQuery)
                .toList();
        return ResponseEntity.ok(Map.of("history", List.of(), "related", related));
    }

    @GetMapping("/api/search/ranked")
    public ResponseEntity<?> ranked(@RequestParam(value = "q", required = false) String q) {
        String query = q == null ? "" : q.trim();
        if (!validQuery(query)) {
            return invalidQuery();
        }
        if (!tavilyConfigured || ranker.isEmpty()) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_UNAVAILABLE", "排名搜尋目前無法使用。");
        }

        try {
            return ResponseEntity.ok(ranker.orElseThrow().rank(query));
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
        }
    }

    private static boolean validQuery(String query) {
        return query.codePointCount(0, query.length()) <= 200 && !BLANK_QUERY.matcher(query).matches();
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
