package com.example.moogle.controller;

import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.Keyword;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import com.example.moogle.service.KeywordService;
import com.example.moogle.service.PageRanker;
import com.example.moogle.service.SearchHistoryService;
import com.example.moogle.service.TagService;
import com.example.moogle.service.SiteRanker;
import com.example.moogle.service.TavilySearchService;
import com.example.moogle.service.WebCrawler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SearchControllerTest {
    private static final String RANKED = "/api/search/ranked";
    private final TavilySearchService search = mock(TavilySearchService.class);
    private final KeywordService keywords = mock(KeywordService.class);
    private final WebCrawler crawler = mock(WebCrawler.class, invocation -> {
        if (invocation.getMethod().getReturnType() != CrawlResult.class) {
            return RETURNS_DEFAULTS.answer(invocation);
        }
        String url = invocation.getArgument(0);
        WebNode root = url.startsWith("https://a.")
                ? new WebNode(new WebPage(url, "song", "", List.of()),
                        List.of(new WebNode(new WebPage(url + "/child", "", "song song", List.of()), List.of())))
                : null;
        return new CrawlResult(root, root == null);
    });
    private final SearchHistoryService history = new SearchHistoryService();
    private final SiteRanker site = new SiteRanker(new PageRanker());
    private final TagService tags = new TagService();
    private final MockMvc mvc = mvc(true, "test-only", Optional.of(crawler));

    @Test
    void rejectsInvalidQueriesBeforeCallingDependencies() throws Exception {
        for (String endpoint : List.of(RANKED, "/api/search/suggestions")) {
            mvc.perform(get(endpoint)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_QUERY"));
            for (String query : List.of("", "   ", "\u3000", "\u00A0\t\u3000", "a".repeat(201))) {
                mvc.perform(get(endpoint).param("q", query)).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("INVALID_QUERY"));
            }
        }
        verifyNoInteractions(search, keywords, crawler);
    }

    @Test
    void reportsUnavailableWhenDisabledUnconfiguredOrMissingModule() throws Exception {
        for (MockMvc unavailable : List.of(mvc(false, "test-only", Optional.of(crawler)),
                mvc(true, " ", Optional.of(crawler)), mvc(true, "test-only", Optional.empty()))) {
            unavailable.perform(get(RANKED).param("q", "song")).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("SEARCH_UNAVAILABLE"));
        }
        verifyNoInteractions(search, keywords, crawler);
    }

    @Test
    void distinguishesEmptyUpstreamTimeoutAndLocalFailures() throws Exception {
        when(search.searchCandidates("empty")).thenReturn(List.of());
        when(search.searchCandidates("bad")).thenThrow(new IllegalStateException("private detail"));
        when(search.searchCandidates("slow")).thenThrow(new IllegalStateException(new SocketTimeoutException()));
        when(search.searchCandidates("local")).thenReturn(List.of(candidate("a", 1)));
        when(keywords.getKeywords("local")).thenThrow(new IllegalStateException("private detail"));

        mvc.perform(get(RANKED).param("q", "  empty  ")).andExpect(status().isOk())
                .andExpect(content().json("[]"));
        mvc.perform(get(RANKED).param("q", "bad")).andExpect(status().isBadGateway())
                .andExpect(content().json("""
                        {"code":"SEARCH_FAILED","message":"搜尋失敗，請稍後再試。"}
                        """));
        mvc.perform(get(RANKED).param("q", "slow")).andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("SEARCH_TIMEOUT"));
        mvc.perform(get(RANKED).param("q", "local")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @Test
    void returnsOrderedNumericScoresAndPartialFlagsThroughTheRealRanker() throws Exception {
        var first = new SearchCandidate("Same title", "https://a.genius.com/song", "Summary", 1);
        var second = new SearchCandidate("Same title", "https://b.spotify.com/song", "Summary", 2);
        when(search.searchCandidates("song")).thenReturn(List.of(second, first));
        when(keywords.getKeywords("song")).thenReturn(List.of(new Keyword("song", "core", 5)));

        mvc.perform(get(RANKED).param("q", "song")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].url").value(first.url()))
                .andExpect(jsonPath("$[0].siteScore").value(20.0))
                .andExpect(jsonPath("$[0].pageScore").value(15.0))
                .andExpect(jsonPath("$[0].partial").value(false))
                .andExpect(jsonPath("$[0].scored").value(true))
                .andExpect(jsonPath("$[0].rankSource").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].rankScore").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].fallbackScore").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].keywordMatched").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].tags[0]").value("歌詞網站"))
                .andExpect(jsonPath("$[0].tags[1]").value("內容完整"))
                .andExpect(jsonPath("$[0].subPages[0].url").value(first.url() + "/child"))
                .andExpect(jsonPath("$[0].subPages[0].depth").value(1))
                .andExpect(jsonPath("$[0].subPages[0].pageScore").value(10.0))
                .andExpect(jsonPath("$[1].url").value(second.url()))
                .andExpect(jsonPath("$[1].scored").value(false))
                .andExpect(jsonPath("$[1].tags[0]").value("串流平台"))
                .andExpect(jsonPath("$[1].pageScore").hasJsonPath())
                .andExpect(jsonPath("$[1].pageScore").isEmpty())
                .andExpect(jsonPath("$[1].siteScore").hasJsonPath())
                .andExpect(jsonPath("$[1].siteScore").isEmpty());
    }

    @Test
    void preservesLegacyResponseWhenRankingModulesAreAbsent() throws Exception {
        when(search.search("song")).thenReturn(Map.of("Song", "https://example.com/song"));
        mvc(true, "test-only", Optional.empty()).perform(get("/api/search").param("q", " song "))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"Song":"https://example.com/song"}
                        """));
    }

    @Test
    void servesRelatedSuggestionsWithoutTavilyOrInventedHistory() throws Exception {
        var unavailable = mvc(false, "", Optional.empty());
        unavailable.perform(get("/api/search/suggestions").param("q", "  jazz  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.history").isEmpty())
                .andExpect(jsonPath("$.related.length()").value(KeywordService.RELATED_SEARCH_SUFFIXES.size()))
                .andExpect(jsonPath("$.related[0]").value("jazz 歌詞"))
                .andExpect(jsonPath("$.related[5]").value("jazz 吉他譜"));
        unavailable.perform(get("/api/search/suggestions").param("q", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_QUERY"));
        verifyNoInteractions(search, keywords, crawler);
    }

    @Test
    void recordsSuccessfulRankedSearchesAndDeduplicatesSuggestionsWithinTheLimit() throws Exception {
        String historyTerm = "Ｊａｚｚ　歌詞";
        when(search.searchCandidates(historyTerm)).thenReturn(List.of());
        when(search.searchCandidates("jazz album")).thenReturn(List.of());
        when(search.searchCandidates("jazz failed")).thenThrow(new IllegalStateException());

        mvc.perform(get(RANKED).param("q", historyTerm)).andExpect(status().isOk());
        mvc.perform(get(RANKED).param("q", historyTerm)).andExpect(status().isOk());
        mvc.perform(get(RANKED).param("q", "jazz album")).andExpect(status().isOk());
        mvc.perform(get(RANKED).param("q", "jazz failed")).andExpect(status().isBadGateway());

        for (int i = 0; i < 2; i++) {
            mvc.perform(get("/api/search/suggestions").param("q", "jazz"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.history.length()").value(2))
                    .andExpect(jsonPath("$.history[0]").value(historyTerm))
                    .andExpect(jsonPath("$.history[1]").value("jazz album"))
                    .andExpect(jsonPath("$.related.length()").value(5))
                    .andExpect(jsonPath("$.related[0]").value("jazz 專輯"));
        }

        history.record("jazz trio");
        history.record("jazz band");
        mvc.perform(get("/api/search/suggestions").param("q", "jazz"))
                .andExpect(jsonPath("$.history.length()").value(4))
                .andExpect(jsonPath("$.related.length()").value(4));
    }

    private MockMvc mvc(boolean enabled, String apiKey, Optional<WebCrawler> webCrawler) {
        var controller = new SearchController(search, Optional.of(keywords), webCrawler,
                Optional.of(site), tags, history, enabled, apiKey);
        return MockMvcBuilders.standaloneSetup(controller).build();
    }

    private static SearchCandidate candidate(String host, int rank) {
        return new SearchCandidate("Same title", "https://" + host + ".example/song", "Summary", rank);
    }
}
