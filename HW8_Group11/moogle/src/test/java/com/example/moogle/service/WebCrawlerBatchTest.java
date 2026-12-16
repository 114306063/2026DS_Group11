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
                    "<title>" + uri.getHost() + "</title><p>Music</p>"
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

    private static void awaitRoots(CountDownLatch latch) {
        try {
            assertTrue(latch.await(3, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(e);
        }
    }

    @Test
    void fourthRootCanStartWhileFirstRootIsStillWaiting() {
        var fourth = new CountDownLatch(1);
        var crawler = new WebCrawler((uri, limit) -> {
            if (uri.getPath().equals("/robots.txt")) return reply(404, "text/plain", "");
            if (uri.getHost().equals("site1.example")) awaitRoots(fourth);
            if (uri.getHost().equals("site4.example")) fourth.countDown();
            return reply(200, "text/html", "Music");
        }, System::nanoTime);

        var batch = crawler.crawlCandidates(candidates(4), deadline());
        assertEquals(4, batch.results().size());
        for (var result : batch.results()) {
            assertNotNull(result.root());
            assertFalse(result.partial());
        }
    }

    @Test
    void lateRootTimeoutOnlyMarksSitesWithUnfinishedWorkPartial() {
        var lastRoots = new CountDownLatch(3);
        var clock = new AtomicLong();
        var crawler = new WebCrawler((uri, limit) -> {
            // Occupy all slots before expiring the clock so roots 1–3 have finished.
            if (uri.getHost().matches("site[456].example")) {
                lastRoots.countDown();
                awaitRoots(lastRoots);
                clock.set(limit);
            }
            if (uri.getPath().equals("/robots.txt")) return reply(404, "text/plain", "");
            String body = switch (uri.getHost()) {
                case "site2.example" -> "<a href='/'>self</a><a href='https://other.example/'>external</a>";
                case "site3.example" -> "<a href='/child'>pending</a>";
                default -> "No links";
            };
            return reply(200, "text/html", body);
        }, clock::get);

        var batch = crawler.crawlCandidates(candidates(6), TimeUnit.SECONDS.toNanos(30));

        assertTrue(batch.deadlineExceeded());
        assertFalse(batch.capacityRejected());
        var results = batch.results();
        assertEquals(List.of(false, false, true, true, true, true),
                results.stream().map(CrawlResult::partial).toList());
        for (int i = 0; i < 3; i++) assertNotNull(results.get(i).root());
        for (int i = 3; i < 6; i++) assertNull(results.get(i).root());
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
    @Test
    void deadlineKeepsPreviouslyFetchedDescendants()
            throws Exception {

        var slowChildEntered = new CountDownLatch(1);
        var releaseSlowChild = new CountDownLatch(1);

        var crawler = new WebCrawler((uri, limit) -> {

            return switch (uri.getPath()) {

                case "/robots.txt" ->
                        reply(404, "text/plain", "");

                case "/" ->
                        reply(200, "text/html",
                                "<a href='/a'>A</a>"
                                + "<a href='/b'>B</a>");

                case "/a" ->
                        reply(200, "text/html",
                                "<a href='/a1'>A1</a>");

                case "/a1" ->
                        reply(200, "text/html", "Music A1");

                case "/b" -> {

                    slowChildEntered.countDown();

                    try {
                        releaseSlowChild.await(
                                5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {

                        Thread.currentThread().interrupt();

                        throw new java.io.IOException(e);
                    }

                    yield reply(
                            200, "text/html", "Music B"
                    );
                }

                default ->
                        reply(404, "text/plain", "");
            };

        }, System::nanoTime);

        ExecutorService caller =
                Executors.newSingleThreadExecutor();

        try {

            long limit = System.nanoTime()
                    + TimeUnit.SECONDS.toNanos(3);

            var future = caller.submit(
                    () -> crawler.crawlCandidates(
                            candidates(1), limit
                    )
            );

            assertTrue(slowChildEntered.await(
                    2, TimeUnit.SECONDS));

            var batch = future.get(
                    5, TimeUnit.SECONDS);

            var result = batch.results().get(0);

            assertTrue(batch.deadlineExceeded());
            assertTrue(result.partial());
            assertNotNull(result.root());

            assertEquals(
                    1, result.root().children().size()
            );

            var a = result.root().children().get(0);

            assertTrue(a.page().url().endsWith("/a"));

            assertEquals(1, a.children().size());

            assertTrue(
                    a.children().get(0)
                            .page().url().endsWith("/a1")
            );

        } finally {

            releaseSlowChild.countDown();
            caller.shutdownNow();
        }
    }

    @Test
    void selectedChildExhaustingRedirectBudgetIsPartial() {

        var requests = new AtomicInteger();

        var crawler = new WebCrawler((uri, limit) -> {

            requests.incrementAndGet();

            String path = uri.getPath();

            if (path.equals("/robots.txt")) {

                return reply(404, "text/plain", "");
            }

            if (path.equals("/")) {

                return reply(
                        200, "text/html",
                        "<a href='/redirect1'>Child</a>"
                );
            }

            if (path.startsWith("/redirect")) {

                int number = Integer.parseInt(
                        path.substring("/redirect".length())
                );

                return new WebCrawler.Reply(
                        302,
                        "",
                        "/redirect" + (number + 1),
                        new byte[0]
                );
            }

            return reply(404, "text/plain", "");

        }, System::nanoTime);

        var batch = crawler.crawlCandidates(
                candidates(1), deadline());

        var result = batch.results().get(0);

        assertNotNull(result.root());
        assertTrue(result.partial());

        assertEquals(10, requests.get());

        assertTrue(
                result.root().children().isEmpty()
        );

        assertFalse(batch.capacityRejected());
        assertFalse(batch.deadlineExceeded());
    }
        @Test
    void globalPoolEnforcesEightWorkersAndThirtyTwoQueuedTasks()
            throws Exception {

        var entered = new CountDownLatch(8);
        var release = new CountDownLatch(1);

        var active = new AtomicInteger();
        var maximum = new AtomicInteger();

        var crawler = new WebCrawler((uri, limit) -> {

            int current = active.incrementAndGet();

            maximum.accumulateAndGet(
                    current, Math::max
            );

            entered.countDown();

            try {

                if (!release.await(
                        20, TimeUnit.SECONDS)) {

                    throw new java.io.IOException(
                            "Test worker timed out"
                    );
                }

                // Finish at robots verification to avoid
                // submitting a second expansion phase.
                return reply(503, "text/plain", "");

            } catch (InterruptedException e) {

                Thread.currentThread().interrupt();

                throw new java.io.IOException(e);

            } finally {

                active.decrementAndGet();
            }

        }, System::nanoTime);

        ExecutorService callers =
                Executors.newFixedThreadPool(40);

        List<Future<CrawlBatch>> pending =
                new ArrayList<>();

        try {

            long limit = System.nanoTime()
                    + TimeUnit.SECONDS.toNanos(30);

            // Occupy all eight global workers.
            for (int i = 1; i <= 8; i++) {

                SearchCandidate input = candidate(i);

                pending.add(callers.submit(
                        () -> crawler.crawlCandidates(
                                List.of(input), limit)
                ));
            }

            assertTrue(
                    entered.await(5, TimeUnit.SECONDS),
                    "Eight workers should start"
            );

            assertEquals(8, active.get());

            // Fill all thirty-two queue positions.
            for (int i = 9; i <= 40; i++) {

                SearchCandidate input = candidate(i);

                pending.add(callers.submit(
                        () -> crawler.crawlCandidates(
                                List.of(input), limit)
                ));
            }

            awaitQueueSize(32);

            assertEquals(
                    8, WebCrawler.activeCrawlWorkers()
            );

            assertEquals(
                    32, WebCrawler.queuedCrawlTasks()
            );

            // The forty-first job must be rejected.
            var rejected = crawler.crawlCandidates(
                    List.of(candidate(41)),
                    deadline()
            );

            assertTrue(rejected.capacityRejected());
            assertFalse(rejected.deadlineExceeded());

            assertEquals(
                    1, rejected.results().size()
            );

            assertTrue(
                    rejected.results().get(0).partial()
            );

            assertNull(
                    rejected.results().get(0).root()
            );

            assertEquals(8, maximum.get());

            // Allow all previously accepted jobs to finish.
            release.countDown();

            for (var future : pending) {

                var batch = future.get(
                        10, TimeUnit.SECONDS
                );

                assertFalse(batch.capacityRejected());
                assertFalse(batch.deadlineExceeded());

                assertEquals(
                        1, batch.results().size()
                );
            }

            assertEquals(8, maximum.get());

            awaitQueueSize(0);

            // Verify that the pool can accept new work again.
            var recovered = new WebCrawler((uri, d) -> {

                if (uri.getPath().equals("/robots.txt")) {
                    return reply(404, "text/plain", "");
                }

                return reply(
                        200, "text/html", "Music"
                );

            }, System::nanoTime);

            var result = recovered.crawlCandidates(
                    List.of(candidate(42)),
                    deadline()
            );

            assertFalse(result.capacityRejected());
            assertFalse(result.deadlineExceeded());
            assertNotNull(result.results().get(0).root());
            assertFalse(result.results().get(0).partial());

        } finally {

            release.countDown();

            callers.shutdownNow();

            callers.awaitTermination(
                    5, TimeUnit.SECONDS
            );
        }
    }

    @Test
    void expiredQueuedJobsAreCancelledWithoutFetching()
            throws Exception {

        var entered = new CountDownLatch(8);
        var release = new CountDownLatch(1);

        var blocker = new WebCrawler((uri, limit) -> {

            entered.countDown();

            try {

                release.await(
                        15, TimeUnit.SECONDS
                );

                return reply(503, "text/plain", "");

            } catch (InterruptedException e) {

                Thread.currentThread().interrupt();

                throw new java.io.IOException(e);
            }

        }, System::nanoTime);

        ExecutorService callers =
                Executors.newFixedThreadPool(8);

        List<Future<CrawlBatch>> pending =
                new ArrayList<>();

        try {

            long blockerDeadline = System.nanoTime()
                    + TimeUnit.SECONDS.toNanos(20);

            // Keep every global worker occupied.
            for (int i = 1; i <= 8; i++) {

                SearchCandidate input = candidate(i);

                pending.add(callers.submit(
                        () -> blocker.crawlCandidates(
                                List.of(input),
                                blockerDeadline
                        )
                ));
            }

            assertTrue(
                    entered.await(5, TimeUnit.SECONDS)
            );

            var unexpectedRequests =
                    new AtomicInteger();

            var queuedCrawler = new WebCrawler(
                    (uri, limit) -> {

                        unexpectedRequests.incrementAndGet();

                        return reply(
                                200, "text/html", "Music"
                        );

                    },
                    System::nanoTime
            );

            long shortDeadline = System.nanoTime()
                    + TimeUnit.SECONDS.toNanos(1);

            // These jobs cannot start before the deadline.
            var batch = queuedCrawler.crawlCandidates(
                    candidates(3),
                    shortDeadline
            );

            assertTrue(batch.deadlineExceeded());
            assertFalse(batch.capacityRejected());

            assertEquals(
                    3, batch.results().size()
            );

            for (var result : batch.results()) {

                assertNull(result.root());
                assertTrue(result.partial());
            }

            assertEquals(
                    0, unexpectedRequests.get()
            );

            // Cancelled queued jobs must be removed.
            awaitQueueSize(0);

            release.countDown();

            for (var future : pending) {

                future.get(10, TimeUnit.SECONDS);
            }

            assertEquals(
                    0, unexpectedRequests.get()
            );

        } finally {

            release.countDown();

            callers.shutdownNow();

            callers.awaitTermination(
                    5, TimeUnit.SECONDS
            );
        }
    }

    private static void awaitQueueSize(int expected)
            throws InterruptedException {

        long limit = System.nanoTime()
                + TimeUnit.SECONDS.toNanos(5);

        while (WebCrawler.queuedCrawlTasks() != expected
                && System.nanoTime() - limit < 0) {

            Thread.sleep(10);
        }

        assertEquals(
                expected,
                WebCrawler.queuedCrawlTasks()
        );
    }
}