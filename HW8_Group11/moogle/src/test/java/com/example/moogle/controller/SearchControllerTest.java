package com.example.moogle.controller;

import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import com.example.moogle.service.KeywordService;
import com.example.moogle.service.PageRanker;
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

import static org.mockito.ArgumentMatchers.any;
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
                ? new WebNode(new WebPage(url, "", "", List.of()), List.of()) : null;
        return new CrawlResult(root, true);
    });
    private final PageRanker page = mock(PageRanker.class);
    private final SiteRanker site = mock(SiteRanker.class);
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
        verifyNoInteractions(search, keywords, crawler, page, site);
    }

    @Test
    void reportsUnavailableWhenDisabledUnconfiguredOrMissingModule() throws Exception {
        for (MockMvc unavailable : List.of(mvc(false, "test-only", Optional.of(crawler)),
                mvc(true, " ", Optional.of(crawler)), mvc(true, "test-only", Optional.empty()))) {
            unavailable.perform(get(RANKED).param("q", "song")).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("SEARCH_UNAVAILABLE"));
        }
        verifyNoInteractions(search, keywords, crawler, page, site);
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
        var first = candidate("a", 1);
        var second = candidate("b", 2);
        when(search.searchCandidates("song")).thenReturn(List.of(second, first));
        when(keywords.getKeywords("song")).thenReturn(List.of());
        when(page.calculateScore(any(), any())).thenReturn(12.5);
        when(site.calculateTreeScore(any(), any())).thenReturn(12.5);

        mvc.perform(get(RANKED).param("q", "song")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].url").value(first.url()))
                .andExpect(jsonPath("$[0].siteScore").isNumber())
                .andExpect(jsonPath("$[0].pageScore").value(12.5))
                .andExpect(jsonPath("$[0].partial").value(true))
                .andExpect(jsonPath("$[0].scored").value(true))
                .andExpect(jsonPath("$[0].tags").isEmpty())
                .andExpect(jsonPath("$[0].subPages").isEmpty())
                .andExpect(jsonPath("$[1].url").value(second.url()))
                .andExpect(jsonPath("$[1].scored").value(false))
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
                .andExpect(jsonPath("$.related.length()").value(6))
                .andExpect(jsonPath("$.related[0]").value("jazz 歌詞"))
                .andExpect(jsonPath("$.related[5]").value("jazz 吉他譜"));
        unavailable.perform(get("/api/search/suggestions").param("q", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_QUERY"));
        verifyNoInteractions(search, keywords, crawler, page, site);
    }

    private MockMvc mvc(boolean enabled, String apiKey, Optional<WebCrawler> webCrawler) {
        var controller = new SearchController(search, Optional.of(keywords), webCrawler,
                Optional.of(page), Optional.of(site), enabled, apiKey);
        return MockMvcBuilders.standaloneSetup(controller).build();
    }

    private static SearchCandidate candidate(String host, int rank) {
        return new SearchCandidate("Same title", "https://" + host + ".example/song", "Summary", rank);
    }
}
