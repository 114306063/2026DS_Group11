package com.example.moogle.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import java.io.*;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class TavilySearchServiceTest {
    final RestTemplate client = new RestTemplate();
    final MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    final TavilySearchService search = new TavilySearchService(true, "fixture", client);
    final String endpoint = "https://api.tavily.com/search";

    String fixture() throws IOException {
        try (var stream = getClass().getResourceAsStream("/crawler/candidates.json")) {
            return new String(Objects.requireNonNull(stream).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test void retainsOriginalRanksDescriptionsAndSameTitle() throws IOException {
        server.expect(requestTo(endpoint)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer fixture"))
                .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));
        var results = search.searchCandidates("music");
        assertEquals(List.of(1, 3), results.stream().map(c -> c.originalRank()).toList());
        assertEquals("Song", results.get(1).title());
        assertEquals("Third", results.get(1).description());
        server.verify();
    }

    @Test void skipsSchemelessCandidateWithoutLosingValidResultsOrRenumbering() {
        String response = """
                {"results":[{"url":"https://music.example/a"},
                            {"url":"//music.example/b"},
                            {"url":"https://music.example/c"}]}
                """;
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        var results = search.searchCandidates("music");

        assertEquals(List.of("https://music.example/a", "https://music.example/c"),
                results.stream().map(c -> c.url()).toList());
        assertEquals(List.of(1, 3), results.stream().map(c -> c.originalRank()).toList());
        server.verify();
    }

    @Test void legacyMapKeepsLastUrlForRepeatedTitle() throws IOException {
        server.expect(requestTo(endpoint)).andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));
        assertEquals("https://music.example/b", search.search("music").get("Song"));
    }

    @Test void validEmptyAndMalformedResponseDiffer() {
        server.expect(once(), requestTo(endpoint)).andRespond(withSuccess("{\"results\":[]}", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(endpoint)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertTrue(search.searchCandidates("music").isEmpty());
        assertEquals(HttpStatus.BAD_GATEWAY, assertThrows(TavilySearchService.SearchFailure.class,
                () -> search.searchCandidates("music")).status);
    }

    @Test void upstreamAndTimeoutHaveDifferentStatuses() {
        server.expect(requestTo(endpoint)).andRespond(withServerError());
        server.expect(requestTo(endpoint)).andRespond(request -> { throw new SocketTimeoutException(); });
        for (HttpStatus status : List.of(HttpStatus.BAD_GATEWAY, HttpStatus.GATEWAY_TIMEOUT)) {
            assertEquals(status, assertThrows(TavilySearchService.SearchFailure.class,
                    () -> search.searchCandidates("music")).status);
        }
    }

    @Test void unavailableMakesNoRequestAndLegacyReturnsEmpty() {
        for (var unavailable : List.of(new TavilySearchService(false, "fixture", client),
                new TavilySearchService(true, "", client))) {
            assertTrue(unavailable.search("music").isEmpty());
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(TavilySearchService.SearchFailure.class,
                    () -> unavailable.searchCandidates("music")).status);
        }
    }

    @Test void clipsUpstreamToTenAndResetsBetweenQueries() {
        var rows = new ArrayList<String>();
        for (int i = 0; i < 12; i++) rows.add("{\"url\":\"https://music.example/" + i + "\"}");
        server.expect(org.springframework.test.web.client.ExpectedCount.twice(), requestTo(endpoint))
                .andRespond(withSuccess("{\"results\":[" + String.join(",", rows) + "]}", MediaType.APPLICATION_JSON));
        for (String query : List.of("first", "second")) {
            var results = search.searchCandidates(query);
            assertEquals(10, results.size());
            assertEquals("", results.get(9).description());
        }
    }
    @Test
    void rankedSearchSendsExpandedQueryExactlyOnce()
            throws IOException {

        long deadline = System.nanoTime()
                + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);

        server.expect(once(), requestTo(endpoint))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {
                            "query": "Queen music band",
                            "max_results": 10
                        }
                        """))
                .andRespond(
                        withSuccess(
                                fixture(),
                                MediaType.APPLICATION_JSON
                        )
                );

        var results = search.searchCandidates(
                "Queen music band", deadline);

        assertEquals(
                        List.of(1, 3),
                        results.stream()
                                .map(c -> c.originalRank())
                                .toList()
                );

                server.verify();
        }

        @Test
        void rankedSearchExpiredDeadlineMakesNoRequest() {

                var clock =
                        new java.util.concurrent.atomic.AtomicLong(100);

                var worker = new TavilySearchService(
                        true, "fixture", client, clock::get);

                var failure = assertThrows(
                        TavilySearchService.SearchFailure.class,
                        () -> worker.searchCandidates("Queen", 100)
                );

                assertEquals(
                        HttpStatus.GATEWAY_TIMEOUT,
                        failure.status
                );

                server.verify();
        }

        @Test
        void rankedSearchRejectsResponseAfterDeadline() {

                long deadline = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);

                var clock =
                        new java.util.concurrent.atomic.AtomicLong(0);

                var worker = new TavilySearchService(
                        true, "fixture", client, clock::get);

                server.expect(once(), requestTo(endpoint))
                        .andRespond(request -> {

                        clock.set(deadline);

                        return withSuccess(
                                "{\"results\":[]}",
                                MediaType.APPLICATION_JSON
                        ).createResponse(request);
                        });

                var failure = assertThrows(
                        TavilySearchService.SearchFailure.class,
                        () -> worker.searchCandidates("Queen", deadline)
                );

                assertEquals(
                        HttpStatus.GATEWAY_TIMEOUT,
                        failure.status
                );

                server.verify();
        }

        @Test
        void rankedSearchDoesNotRetryEmptyResults() {

                long deadline = System.nanoTime()
                        + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);

                server.expect(once(), requestTo(endpoint))
                        .andRespond(
                                withSuccess(
                                        "{\"results\":[]}",
                                        MediaType.APPLICATION_JSON
                                )
                        );

                assertTrue(
                        search.searchCandidates(
                                "Queen music band", deadline
                        ).isEmpty()
                );

                server.verify();
        }

        @Test
        void rankedSearchDoesNotRetryUpstreamFailure() {

                long deadline = System.nanoTime()
                        + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);

                server.expect(once(), requestTo(endpoint))
                        .andRespond(withServerError());

                var failure = assertThrows(
                        TavilySearchService.SearchFailure.class,
                        () -> search.searchCandidates(
                                "Queen music band", deadline)
                );

                assertEquals(
                        HttpStatus.BAD_GATEWAY,
                        failure.status
                );

                server.verify();
        }
        }
