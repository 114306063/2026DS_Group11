package com.example.moogle.controller;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.example.moogle.SearchSettings;
import com.example.moogle.model.CrawlBatch;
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
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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

    @Test
    void exposesV12OnlyWhenRequestedAndUsesOriginalTermsForBothScoreSources() throws Exception {
        var actualKeywords = new KeywordService();
        var controller = new SearchController(search, Optional.of(actualKeywords), Optional.of(crawler),
                Optional.of(site), tags, history, settings(), true, "test-only");
        var v12 = MockMvcBuilders.standaloneSetup(controller).addFilters(new RankedSearchCompletionFilter()).build();
        var web = new SearchCandidate("Queen", "https://genius.com/queen", "Queen", 1);
        var summary = new SearchCandidate("Queen", "https://spotify.com/queen", "", 2);
        var original = new SearchCandidate("music band", "https://example.com/other", "", 3);
        var zero = new SearchCandidate("Queen", "https://example.com/zero", "Queen", 4);
        var rows = List.of(web, summary, original, zero);
        var root = new WebNode(new WebPage(web.url(), "Queen", "", List.of()), List.of());
        var zeroRoot = new WebNode(new WebPage(zero.url(), "", "", List.of()), List.of());
        var batch = new CrawlBatch(List.of(new CrawlResult(root, false), new CrawlResult(null, true),
                new CrawlResult(null, true), new CrawlResult(zeroRoot, true)), false, false);
        when(search.searchCandidates(eq("Queen music band"), anyLong())).thenReturn(rows);
        when(crawler.crawlCandidates(eq(rows), anyLong())).thenReturn(batch);

        var response = v12.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].rankSource").value("WEB"))
                .andExpect(jsonPath("$[0].keywordMatched").value(true))
                .andExpect(jsonPath("$[1].rankSource").value("SUMMARY"))
                .andExpect(jsonPath("$[1].siteScore").isEmpty())
                .andExpect(jsonPath("$[1].tags[0]").value("串流平台"))
                .andExpect(jsonPath("$[2].rankSource").value("WEB"))
                .andExpect(jsonPath("$[2].rankScore").value(0.0))
                .andExpect(jsonPath("$[2].partial").value(true))
                .andExpect(jsonPath("$[3].rankSource").value("ORIGINAL"))
                .andExpect(jsonPath("$[3].rankScore").isEmpty())
                .andReturn();
        String json = response.getResponse().getContentAsString();
        Number webScore = JsonPath.read(json, "$[0].rankScore");
        Number fallbackScore = JsonPath.read(json, "$[1].fallbackScore");
        assertThat(fallbackScore.doubleValue()).isEqualTo(webScore.doubleValue() * 0.75);
        var deadline = ArgumentCaptor.forClass(Long.class);
        v12.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                .andExpect(status().isOk()).andExpect(content().json(json));
        verify(search, times(1)).searchCandidates(eq("Queen music band"), deadline.capture());
        verify(crawler).crawlCandidates(rows, deadline.getValue());
        assertThat(history.suggestions("Que", 8)).containsExactly("Queen");

        when(search.searchCandidates("Queen")).thenReturn(List.of());
        v12.perform(get(RANKED).param("q", "Queen")).andExpect(status().isOk())
                .andExpect(content().json("[]"));
        verify(search).searchCandidates("Queen");
    }

    @Test
    void retriesAV12TimeoutAndCachesTheSubsequentEmptySuccess() throws Exception {
        var controller = new SearchController(search, Optional.of(new KeywordService()), Optional.of(crawler),
                Optional.of(site), tags, history, settings(), true, "test-only");
        var v12 = MockMvcBuilders.standaloneSetup(controller).addFilters(new RankedSearchCompletionFilter()).build();
        when(search.searchCandidates(eq("Queen music band"), anyLong()))
                .thenThrow(new IllegalStateException(new SocketTimeoutException()))
                .thenReturn(List.of());

        v12.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                .andExpect(status().isGatewayTimeout());
        assertThat(history.suggestions("Que", 8)).isEmpty();
        for (int i = 0; i < 2; i++) {
            v12.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                    .andExpect(status().isOk()).andExpect(content().json("[]"));
        }
        verify(search, times(2)).searchCandidates(eq("Queen music band"), anyLong());
        verifyNoInteractions(crawler);
        assertThat(history.suggestions("Que", 8)).containsExactly("Queen");
    }


    @Test
    void coalescesThreeAndFiveHttpRequestsWhileKeepingDifferentQueriesSeparate() throws Exception {
        var actualKeywords = new KeywordService();
        var trackedHistory = spy(new SearchHistoryService());
        var controller = new SearchController(search, Optional.of(actualKeywords), Optional.of(crawler),
                Optional.of(site), tags, trackedHistory, settings(), true, "test-only");
        var v12 = MockMvcBuilders.standaloneSetup(controller).addFilters(new RankedSearchCompletionFilter()).build();
        var queen = new SearchCandidate("Queen", "https://example.com/queen", "", 1);
        var oasis = new SearchCandidate("Oasis", "https://example.com/oasis", "", 1);
        var leaders = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var joins = new CountDownLatch(6);
        var log = (Logger) LoggerFactory.getLogger("com.example.moogle.service.RankedSearchCoordinator");
        var observer = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                if (event.getMessage().equals("ranked_inflight_join")) {
                    joins.countDown();
                }
            }
        };
        observer.start();
        log.addAppender(observer);
        var workers = Executors.newFixedThreadPool(8);
        try {
            for (var item : List.of(queen, oasis)) {
                String expanded = actualKeywords.planQuery(item.title()).searchQuery();
                when(search.searchCandidates(eq(expanded), anyLong())).thenAnswer(call -> {
                    leaders.countDown();
                    assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                    return List.of(item);
                });
                when(crawler.crawlCandidates(eq(List.of(item)), anyLong()))
                        .thenReturn(new CrawlBatch(List.of(new CrawlResult(null, true)), false, false));
            }
            var futures = new ArrayList<Future<?>>();
            for (int i = 0; i < 8; i++) {
                var expected = i < 3 ? queen : oasis;
                futures.add(workers.submit(() -> {
                    v12.perform(get(RANKED).param("q", expected.title()).param("version", "1.2"))
                            .andExpect(status().isOk()).andExpect(jsonPath("$[0].url").value(expected.url()));
                    return null;
                }));
            }
            try {
                assertThat(leaders.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(joins.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                release.countDown();
            }
            for (var future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
            verify(search).searchCandidates(eq(actualKeywords.planQuery("Queen").searchQuery()), anyLong());
            verify(search).searchCandidates(eq(actualKeywords.planQuery("Oasis").searchQuery()), anyLong());
            verify(trackedHistory, times(3)).record("Queen");
            verify(trackedHistory, times(5)).record("Oasis");
        } finally {
            workers.shutdownNow();
            log.detachAppender(observer);
            observer.stop();
        }
    }

    @Test
    void returnsLimitedBatchesWithoutCachingThem() throws Exception {
        var actualKeywords = new KeywordService();
        var controller = new SearchController(search, Optional.of(actualKeywords), Optional.of(crawler),
                Optional.of(site), tags, history, settings(), true, "test-only");
        var v12 = MockMvcBuilders.standaloneSetup(controller).addFilters(new RankedSearchCompletionFilter()).build();
        var candidates = List.of(new SearchCandidate("Queen", "https://example.com/queen", "", 1));
        var results = List.of(new CrawlResult(null, true));
        when(search.searchCandidates(eq("Queen music band"), anyLong())).thenReturn(candidates);
        when(crawler.crawlCandidates(eq(candidates), anyLong()))
                .thenReturn(new CrawlBatch(results, true, false), new CrawlBatch(results, false, true),
                        new CrawlBatch(results, false, false));

        for (int i = 0; i < 4; i++) {
            v12.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].rankSource").value("SUMMARY"))
                    .andExpect(jsonPath("$[0].partial").value(true));
        }
        verify(search, times(3)).searchCandidates(eq("Queen music band"), anyLong());
    }


    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logsHttpTimingAndStagesWithoutLoggingQueryAndSkipsWorkOnCacheHit(CapturedOutput output) throws Exception {
        var actualKeywords = new KeywordService();
        var controller = new SearchController(search, Optional.of(actualKeywords), Optional.of(crawler),
                Optional.of(site), tags, history, settings(), true, "test-only");
        var v12 = MockMvcBuilders.standaloneSetup(controller).addFilters(new RankedSearchCompletionFilter()).build();
        String term = "TimingSecretProbe";
        var rows = List.of(new SearchCandidate(term, "https://example.com/result", "", 1));
        when(search.searchCandidates(eq(term), anyLong())).thenReturn(rows);
        when(crawler.crawlCandidates(eq(rows), anyLong()))
                .thenReturn(new CrawlBatch(List.of(new CrawlResult(null, true)), false, false));
        for (int i = 0; i < 2; i++) {
            v12.perform(get(RANKED).param("q", term).param("version", "1.2")).andExpect(status().isOk());
        }
        assertThat(output.getAll()).contains("query_plan", "tavily", "crawl", "scoring", "sort_and_assemble",
                "ranking_keywords", "legacy_keywords", "page_scoring", "summary_scoring", "site_aggregation",
                "related_keywords",
                "ranked_cache_miss", "ranked_cache_hit", "ranked_work_finished", "ranked_http_finished",
                "serializeAndWriteMs", "requestId", "workId").doesNotContain(term);
        verify(search).searchCandidates(eq(term), anyLong());
    }


    @Test
    void v12RelatedHeaderUsesBResultsOnMissAndHitAndLeavesLegacyJsonAlone() throws Exception {
        var actual = new KeywordService();
        var controller = new SearchController(search, Optional.of(actual), Optional.of(crawler),
                Optional.of(site), tags, history, settings(), true, "test-only");
        var ranked = MockMvcBuilders.standaloneSetup(controller).addFilters(new RankedSearchCompletionFilter()).build();
        var rows = List.of(new SearchCandidate("Freddie Mercury", "https://example.com/profile",
                "《晴天》 Freddie Mercury recorded Bohemian Rhapsody.", 1));
        when(search.searchCandidates(eq("Queen music band"), anyLong())).thenReturn(rows);
        when(crawler.crawlCandidates(eq(rows), anyLong()))
                .thenReturn(new CrawlBatch(List.of(new CrawlResult(null, true)), false, false));

        var first = ranked.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].rankSource").value("ORIGINAL"))
                .andReturn().getResponse();
        String encoded = first.getHeader("X-Moogle-Related-Keywords");
        assertThat(encoded).matches("[A-Za-z0-9_-]+");
        byte[] json = Base64.getUrlDecoder().decode(encoded);
        assertThat(JsonPath.<List<String>>read(new String(json, StandardCharsets.UTF_8), "$"))
                .contains("Freddie Mercury", "Bohemian Rhapsody").doesNotContain("Queen");

        var hit = ranked.perform(get(RANKED).param("q", "Queen").param("version", "1.2"))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(hit.getHeader("X-Moogle-Related-Keywords")).isEqualTo(encoded);
        assertThat(hit.getContentAsString()).isEqualTo(first.getContentAsString());
        verify(search).searchCandidates(eq("Queen music band"), anyLong());

        when(search.searchCandidates("Queen")).thenReturn(rows);
        var legacy = ranked.perform(get(RANKED).param("q", "Queen")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].rankSource").doesNotHaveJsonPath()).andReturn().getResponse();
        assertThat(legacy.getHeader("X-Moogle-Related-Keywords")).isNull();

        when(search.searchCandidates(eq("empty"), anyLong())).thenReturn(List.of());
        var empty = ranked.perform(get(RANKED).param("q", "empty").param("version", "1.2"))
                .andExpect(status().isOk()).andExpect(content().json("[]")).andReturn().getResponse();
        assertThat(empty.getHeader("X-Moogle-Related-Keywords")).isNull();
    }


    private static SearchSettings settings() {
        return new SearchSettings(30000, new SearchSettings.Crawl(3, 8, 32), new SearchSettings.Cache(100, 600));
    }

    private MockMvc mvc(boolean enabled, String apiKey, Optional<WebCrawler> webCrawler) {
        var controller = new SearchController(search, Optional.of(keywords), webCrawler,
                Optional.of(site), tags, history, settings(), enabled, apiKey);
        return MockMvcBuilders.standaloneSetup(controller).addFilters(new RankedSearchCompletionFilter()).build();
    }

    private static SearchCandidate candidate(String host, int rank) {
        return new SearchCandidate("Same title", "https://" + host + ".example/song", "Summary", rank);
    }
}
