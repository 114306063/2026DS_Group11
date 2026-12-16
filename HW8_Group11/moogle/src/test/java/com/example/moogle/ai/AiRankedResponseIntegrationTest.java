package com.example.moogle.ai;

import com.example.moogle.SearchSettings;
import com.example.moogle.controller.SearchController;
import com.example.moogle.model.*;
import com.example.moogle.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Exercises actual ranking controller + AI response advice + AI endpoint over MockMvc. */
class AiRankedResponseIntegrationTest {
    private static final String RANKED = "/api/search/ranked";
    private static final String AI = "/api/ai/overview";
    private final TavilySearchService tavily = mock(TavilySearchService.class);
    private final WebCrawler crawler = mock(WebCrawler.class, invocation ->
            invocation.getMethod().getReturnType() == CrawlResult.class
                    ? new CrawlResult(null, true) : RETURNS_DEFAULTS.answer(invocation));
    private final AtomicInteger calls = new AtomicInteger();
    private final SearchCandidate candidate = new SearchCandidate("Queen band", "https://example.com/queen",
            "Queen is a music band.", 1);

    private MockMvc mvc(boolean enabled) {
        var snapshots = new AiSearchSnapshots(enabled, 8, TimeUnit.MINUTES.toNanos(10), System::nanoTime);
        var settings = new AiOverviewSettings(enabled, "fixture", Duration.ofSeconds(3));
        var service = new AiOverviewService(settings, (query, sources) -> {
            calls.incrementAndGet();
            assertEquals("Queen", query);
            assertEquals(1, sources.size());
            assertEquals(candidate.url(), sources.get(0).url());
            assertEquals(candidate.description(), sources.get(0).description());
            return Map.of("sections", List.of(Map.of("heading", "Music", "items", List.of(
                    Map.of("text", "這是一個音樂樂團。", "sourceIds", List.of(1))))));
        });
        var search = new SearchController(tavily, Optional.of(new KeywordService()), Optional.of(crawler),
                Optional.of(new SiteRanker(new PageRanker())), new TagService(), new SearchHistoryService(),
                new SearchSettings(30000, new SearchSettings.Crawl(3, 8, 32), new SearchSettings.Cache(100, 600)),
                true, "test-only");
        return MockMvcBuilders.standaloneSetup(search, new AiOverviewController(service, enabled, snapshots))
                .setControllerAdvice(new AiRankedResponseAdvice(snapshots)).build();
    }

    private void v12Fixture() {
        when(tavily.searchCandidates(eq("Queen music band"), anyLong())).thenReturn(List.of(candidate));
        when(crawler.crawlCandidates(eq(List.of(candidate)), anyLong())).thenReturn(
                new CrawlBatch(List.of(new CrawlResult(null, true)), false, false));
    }

    @Test void v12HeaderPreservesJsonAndAiDoesNotSearchAgain() throws Exception {
        v12Fixture();
        var mvc = mvc(true);
        var ordinary = mvc(false).perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                .andExpect(status().isOk()).andExpect(header().doesNotExist(AiSearchSnapshots.HEADER)).andReturn();
        var result = mvc.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                .andExpect(status().isOk()).andExpect(header().exists(AiSearchSnapshots.HEADER))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].rankSource").value("SUMMARY"))
                .andExpect(jsonPath("$[0].siteScore").isEmpty()).andReturn();
        assertEquals(ordinary.getResponse().getContentAsString(), result.getResponse().getContentAsString());
        var session = (MockHttpSession) result.getRequest().getSession(false);
        assertNotNull(session);
        var id = result.getResponse().getHeader(AiSearchSnapshots.HEADER);
        var body = "{\"searchId\":\"" + id + "\"}";
        mvc.perform(post(AI).session(new MockHttpSession()).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INSUFFICIENT_DATA"));
        assertEquals(0, calls.get());
        mvc.perform(post(AI).session(session).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.sources[0].url").value(candidate.url()));
        assertEquals(1, calls.get());
        verify(tavily, times(2)).searchCandidates(eq("Queen music band"), anyLong());
        verify(crawler, times(2)).crawlCandidates(eq(List.of(candidate)), anyLong());
    }

    @Test void legacyRankedResponseIsStillAnArrayAndCanIssueEvidence() throws Exception {
        when(tavily.searchCandidates("Queen")).thenReturn(List.of(candidate));
        var mvc = mvc(true);
        var result = mvc.perform(get(RANKED).param("q", "Queen"))
                .andExpect(status().isOk()).andExpect(header().exists(AiSearchSnapshots.HEADER))
                .andExpect(jsonPath("$[0].url").value(candidate.url()))
                .andExpect(jsonPath("$[0].rankSource").doesNotHaveJsonPath()).andReturn();
        var session = (MockHttpSession) result.getRequest().getSession(false);
        mvc.perform(post(AI).session(session).contentType("application/json")
                        .content("{\"searchId\":\"" + result.getResponse().getHeader(AiSearchSnapshots.HEADER) + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCESS"));
        verify(tavily).searchCandidates("Queen");
    }

    @Test void clientSuppliedEvidenceCannotInvokeModelAndNoHeaderForEmptyOrError() throws Exception {
        when(tavily.searchCandidates(eq("Queen music band"), anyLong())).thenReturn(List.of());
        var mvc = mvc(true);
        mvc.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                .andExpect(status().isOk()).andExpect(content().json("[]"))
                .andExpect(header().doesNotExist(AiSearchSnapshots.HEADER));
        mvc.perform(get(RANKED).param("q", " ").param("version", "1.2"))
                .andExpect(status().isBadRequest()).andExpect(header().doesNotExist(AiSearchSnapshots.HEADER));
        var forged = mvc.perform(post(AI).session(new MockHttpSession()).contentType("application/json")
                        .content("{\"query\":\"Queen\",\"results\":[{\"title\":\"Music\",\"url\":\"https://example.net\",\"description\":\"Untrusted\"}]}"))
                .andReturn().getResponse();
        if (forged.getStatus() == 200) assertTrue(forged.getContentAsString().contains("INSUFFICIENT_DATA"));
        else assertEquals(400, forged.getStatus());
        assertEquals(0, calls.get());
    }
}
