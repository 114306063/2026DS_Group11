package com.example.moogle.service;

import com.example.moogle.model.*;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

class WebCrawlerBatchTest {

    private static WebCrawler.Reply reply(
            int status, String type, String body) {

        return new WebCrawler.Reply(
                status,
                type,
                "",
                body.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static SearchCandidate candidate(int rank) {

        return new SearchCandidate(
                "Site " + rank,
                "https://site" + rank + ".example/",
                "Music website",
                rank
        );
    }

    private static List<SearchCandidate> candidates(int count) {

        List<SearchCandidate> result = new ArrayList<>();

        for (int i = 1; i <= count; i++) {
            result.add(candidate(i));
        }

        return result;
    }

    private static long deadline() {

        return System.nanoTime()
                + TimeUnit.SECONDS.toNanos(10);
    }

    @Test
    void emptyBatchReturnsEmptyResults() {

        var crawler = new WebCrawler((uri, limit) -> {
            fail("Empty batch must not fetch anything");
            return null;
        }, System::nanoTime);

        var batch = crawler.crawlCandidates(
                List.of(), deadline());

        assertTrue(batch.results().isEmpty());
        assertFalse(batch.deadlineExceeded());
        assertFalse(batch.capacityRejected());
    }

    @Test
    void batchPreservesCandidateInputOrder() {

        var crawler = new WebCrawler((uri, limit) -> {

            if (uri.getPath().equals("/robots.txt")) {
                return reply(404, "text/plain", "");
            }

            return reply(
                    200, "text/html",
                    "<title>" + uri.getHost() + "</title>"
            );

        }, System::nanoTime);

        var input = List.of(
                candidate(3),
                candidate(1),
                candidate(2)
        );

        var batch = crawler.crawlCandidates(
                input, deadline());

        assertEquals(3, batch.results().size());

        for (int i = 0; i < input.size(); i++) {

            var result = batch.results().get(i);

            assertNotNull(result.root());
            assertFalse(result.partial());

            assertEquals(
                    input.get(i).url(),
                    result.root().page().url()
            );
        }

        assertFalse(batch.deadlineExceeded());
        assertFalse(batch.capacityRejected());
    }

    @Test
    void allRootsAreFetchedBeforeAnyChild() {

        var fetchedRoots = new AtomicInteger();
        var fetchedChildren = new AtomicInteger();
        var earlyChild = new AtomicBoolean(false);

        var crawler = new WebCrawler((uri, limit) -> {

            String path = uri.getPath();

            if (path.equals("/robots.txt")) {
                return reply(404, "text/plain", "");
            }

            if (path.equals("/")) {

                fetchedRoots.incrementAndGet();

                return reply(
                        200, "text/html",
                        "<a href='/child'>Music</a>"
                );
            }

            if (fetchedRoots.get() != 5) {
                earlyChild.set(true);
            }

            fetchedChildren.incrementAndGet();

            return reply(
                    200, "text/html", "Music child"
            );

        }, System::nanoTime);

        var batch = crawler.crawlCandidates(
                candidates(5), deadline());

        assertEquals(5, fetchedRoots.get());
        assertEquals(5, fetchedChildren.get());
        assertFalse(earlyChild.get());

        assertEquals(5, batch.results().size());

        for (var result : batch.results()) {

            assertNotNull(result.root());
            assertFalse(result.partial());

            assertEquals(
                    1, result.root().children().size()
            );
        }
    }

    @Test
    void oneFailedCandidateDoesNotDiscardOtherResults() {

        var crawler = new WebCrawler((uri, limit) -> {

            if (uri.getPath().equals("/robots.txt")) {
                return reply(404, "text/plain", "");
            }

            if (uri.getHost().equals("site2.example")) {
                return reply(503, "text/html", "");
            }

            return reply(
                    200, "text/html", "Music"
            );

        }, System::nanoTime);

        var batch = crawler.crawlCandidates(
                candidates(3), deadline());

        assertEquals(3, batch.results().size());

        assertNotNull(batch.results().get(0).root());
        assertFalse(batch.results().get(0).partial());

        assertNull(batch.results().get(1).root());
        assertTrue(batch.results().get(1).partial());

        assertNotNull(batch.results().get(2).root());
        assertFalse(batch.results().get(2).partial());

        assertFalse(batch.deadlineExceeded());
        assertFalse(batch.capacityRejected());
    }

    @Test
    void expiredDeadlineMakesNoRequests() {

        var requests = new AtomicInteger();

        var crawler = new WebCrawler((uri, limit) -> {

            requests.incrementAndGet();

            return reply(200, "text/html", "Music");

        }, System::nanoTime);

        var batch = crawler.crawlCandidates(
                candidates(4), System.nanoTime());

        assertEquals(0, requests.get());
        assertEquals(4, batch.results().size());

        assertTrue(batch.deadlineExceeded());
        assertFalse(batch.capacityRejected());

        for (var result : batch.results()) {

            assertNull(result.root());
            assertTrue(result.partial());
        }
    }

    @Test
    void perQueryConcurrencyNeverExceedsThree() {

        var active = new AtomicInteger();
        var maximum = new AtomicInteger();
        var firstWave = new CountDownLatch(3);

        var crawler = new WebCrawler((uri, limit) -> {

            if (uri.getPath().equals("/robots.txt")) {
                return reply(404, "text/plain", "");
            }

            int current = active.incrementAndGet();

            maximum.accumulateAndGet(
                    current, Math::max);

            try {

                firstWave.countDown();

                if (!firstWave.await(
                        2, TimeUnit.SECONDS)) {

                    throw new java.io.IOException(
                            "Workers did not overlap"
                    );
                }

                return reply(
                        200, "text/html", "Music"
                );

            } catch (InterruptedException e) {

                Thread.currentThread().interrupt();

                throw new java.io.IOException(e);

            } finally {

                active.decrementAndGet();
            }

        }, System::nanoTime);

        var batch = crawler.crawlCandidates(
                candidates(7), deadline());

        assertEquals(7, batch.results().size());
        assertEquals(3, maximum.get());

        for (var result : batch.results()) {

            assertNotNull(result.root());
            assertFalse(result.partial());
        }
    }

    @Test
    void childDeadlineKeepsFetchedRoot() {

        var clock = new AtomicLong(0);

        var crawler = new WebCrawler((uri, limit) -> {

            String path = uri.getPath();

            if (path.equals("/robots.txt")) {
                return reply(404, "text/plain", "");
            }

            if (path.equals("/")) {

                return reply(
                        200, "text/html",
                        "<a href='/child'>Music</a>"
                );
            }

            clock.set(limit);

            return reply(
                    200, "text/html", "Child"
            );

        }, clock::get);

        var batch = crawler.crawlCandidates(
                candidates(1),
                TimeUnit.SECONDS.toNanos(10)
        );

        assertEquals(1, batch.results().size());

        var result = batch.results().get(0);

        assertNotNull(result.root());
        assertTrue(result.partial());
        assertTrue(batch.deadlineExceeded());

        assertTrue(
                result.root().children().isEmpty()
        );
    }
}