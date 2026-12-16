package com.example.moogle.service;

import com.example.moogle.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import java.util.function.Consumer;

import static com.example.moogle.service.CrawlFailure.Reason.*;
import static com.example.moogle.service.CrawlFailure.Stage.*;

@Service
public class WebCrawler {

    private static final Logger LOG =
            LoggerFactory.getLogger(WebCrawler.class);

    private static final int MAX_DEPTH = 2;
    private static final int MAX_CHILDREN = 3;
    private static final int MAX_REQUESTS = 10;
    private static final int PER_QUERY_LIMIT = 3;
    private static final int GLOBAL_LIMIT = 8;
    private static final int QUEUE_LIMIT = 32;

    private static final ThreadPoolExecutor CRAWL_POOL =
            new ThreadPoolExecutor(
                    GLOBAL_LIMIT,
                    GLOBAL_LIMIT,
                    30,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(QUEUE_LIMIT),
                    task -> {
                        Thread thread =
                                new Thread(task, "moogle-crawl");
                        thread.setDaemon(true);
                        return thread;
                    },
                    new ThreadPoolExecutor.AbortPolicy()
            );

    static int activeCrawlWorkers() {
        return CRAWL_POOL.getActiveCount();
    }

    static int queuedCrawlTasks() {
        return CRAWL_POOL.getQueue().size();
    }

    record Reply(int status, String type, String redirect, byte[] bytes) {

        String mediaType() {
            return type.split(";", 2)[0]
                    .trim().toLowerCase(Locale.ROOT);
        }

        String html() throws IOException {
            Charset charset = StandardCharsets.UTF_8;

            for (String parameter : type.split(";")) {
                String[] pair = parameter.trim().split("=", 2);

                if (pair.length == 2
                        && pair[0].trim().equalsIgnoreCase("charset")) {
                    try {
                        charset = Charset.forName(
                                pair[1].trim().replace("\"", ""));
                    } catch (IllegalArgumentException e) {
                        throw new CrawlFailure(FETCH_FAILED);
                    }
                }
            }

            return new String(bytes, charset);
        }
    }

    interface Fetcher {
        Reply get(URI uri, long deadline) throws IOException;
    }

    private final Fetcher fetcher;
    private final LongSupplier clock;

    public WebCrawler() {
        this(new PublicPageFetcher(), System::nanoTime);
    }

    WebCrawler(Fetcher fetcher, LongSupplier clock) {
        this.fetcher = fetcher;
        this.clock = clock;
    }

    // Preserve the existing v1.1 public method.
    public CrawlResult crawl(String url) {
        return crawl(
                url,
                clock.getAsLong() + TimeUnit.SECONDS.toNanos(30)
        );
    }

    CrawlResult crawl(String url, long deadline) {
        return crawlInternal(
                url, deadline, false,
                UUID.randomUUID().toString(), 1
        );
    }

    // Internal v1.2 entry point.
    // The batch API will reuse this in the next stage.
    CrawlResult crawlRanked(
            String url,
            long deadline,
            String requestId,
            int originalRank) {

        return crawlInternal(
                url, deadline, true,
                requestId, originalRank
        );
    }

    private CrawlResult crawlInternal(
            String url,
            long deadline,
            boolean ranked,
            String requestId,
            int originalRank) {

        URI root = CrawlUrls.canonical(url);

        if (root == null) {
            LOG.atInfo()
                    .addKeyValue("requestId", requestId)
                    .addKeyValue("originalRank", originalRank)
                    .addKeyValue("host", "unknown")
                    .addKeyValue("stage", ROOT)
                    .addKeyValue("depth", 0)
                    .addKeyValue("reason", POLICY_BLOCKED)
                    .addKeyValue("count", 1)
                    .log("crawler_stop");

            return new CrawlResult(null, true);
        }

        var visit = new Visit(
                root.getHost(), deadline,
                ranked, requestId, originalRank
        );

        WebNode node = visit.node(root, 0);
        visit.flushDiagnostics();

        boolean partial = visit.partial || node == null;

        LOG.atInfo()
                .addKeyValue("requestId", requestId)
                .addKeyValue("originalRank", originalRank)
                .addKeyValue("host", root.getHost())
                .addKeyValue("requests", visit.requests)
                .addKeyValue("partial", partial)
                .log("crawler_complete");

        return new CrawlResult(node, partial);
    }
        public CrawlBatch crawlCandidates(
            List<SearchCandidate> candidates,
            long deadlineNanos) {

        String requestId =
                UUID.randomUUID().toString();

        List<CandidateWork> work = new ArrayList<>();

        for (SearchCandidate candidate : candidates) {

            work.add(
                    new CandidateWork(
                            candidate,
                            deadlineNanos,
                            requestId
                    )
            );
        }

        // Phase 1: fetch candidate roots.
        runPhase(work, deadlineNanos, true);

        // Scheduling a finished site can make an unrelated timeout mark it partial.
        List<CandidateWork> expandable =
                new ArrayList<>();

        for (CandidateWork item : work) {

            if (item.rootFinished
                    && item.rootPage != null
                    && !item.deadlineExceeded
                    && !item.capacityRejected
                    && item.visit.requests < MAX_REQUESTS
                    && item.rootPage.links().stream()
                            .map(CrawlUrls::canonical)
                            .anyMatch(item.visit::isUnvisitedChild)) {

                expandable.add(item);

            } else if (item.rootFinished) {

                item.expansionFinished = true;
            }
        }

        runPhase(expandable, deadlineNanos, false);

        List<CrawlResult> results =
                new ArrayList<>();

        boolean deadlineExceeded = false;
        boolean capacityRejected = false;

        for (CandidateWork item : work) {

            item.visit.flushDiagnostics();
            CrawlResult result = item.result();

            results.add(result);

            deadlineExceeded |= item.deadlineExceeded
                || item.visit.deadlineExceeded;
            capacityRejected |= item.capacityRejected || item.visit.capacityRejected;

            LOG.atInfo()
                    .addKeyValue("requestId", requestId)
                    .addKeyValue(
                            "originalRank",
                            item.candidate.originalRank())
                    .addKeyValue("host", item.visit.host)
                    .addKeyValue(
                            "requests", item.visit.requests)
                    .addKeyValue("partial", result.partial())
                    .log("crawler_complete");
        }

        return new CrawlBatch(
                results,
                deadlineExceeded,
                capacityRejected
        );
    }
        private void runPhase(
            List<CandidateWork> work,
            long deadline,
            boolean rootPhase) {

        for (int start = 0;
                start < work.size();
                start += PER_QUERY_LIMIT) {

            int end = Math.min(
                    start + PER_QUERY_LIMIT,
                    work.size()
            );

            Map<CandidateWork, Future<?>> futures =
                    new LinkedHashMap<>();

            for (int i = start; i < end; i++) {

                CandidateWork item = work.get(i);

                                if (Thread.currentThread().isInterrupted()
                        || clock.getAsLong() - deadline >= 0) {

                    item.deadlineExceeded = true;

                    item.visit.record(
                            DEADLINE_EXCEEDED,
                            rootPhase ? ROOT : CHILD,
                            rootPhase ? 0 : 1,
                            null
                    );

                    continue;
                }

                try {

                    Future<?> future =
                            CRAWL_POOL.submit(() -> {

                                if (rootPhase) {
                                    item.fetchRoot();
                                } else {
                                    item.expandRoot();
                                }
                            });

                    futures.put(item, future);

                } catch (RejectedExecutionException e) {

                    item.capacityRejected = true;

                    item.visit.record(
                            CAPACITY_REJECTED,
                            rootPhase ? ROOT : CHILD,
                            rootPhase ? 0 : 1,
                            null
                    );
                }
            }

            for (var entry : futures.entrySet()) {

                CandidateWork item = entry.getKey();
                Future<?> future = entry.getValue();

                try {

                    if (future.isDone()) {

                        future.get();

                    } else {

                        long remaining =
                                deadline - clock.getAsLong();

                        if (remaining <= 0) {

                            throw new TimeoutException();
                        }

                        future.get(
                                remaining,
                                TimeUnit.NANOSECONDS
                        );
                    }

                                } catch (TimeoutException e) {

                    item.deadlineExceeded = true;
                    future.cancel(true);

                    item.visit.record(
                            DEADLINE_EXCEEDED,
                            rootPhase ? ROOT : CHILD,
                            rootPhase ? 0 : 1,
                            null
                    );

                } catch (InterruptedException e) {

                    item.deadlineExceeded = true;
                    future.cancel(true);

                    for (Future<?> pending : futures.values()) {
                        pending.cancel(true);
                    }

                    Thread.currentThread().interrupt();

                } catch (ExecutionException
                        | CancellationException e) {

                    item.visit.record(
                            FETCH_FAILED,
                            rootPhase ? ROOT : CHILD,
                            rootPhase ? 0 : 1,
                            null
                    );
                }
            }

            CRAWL_POOL.purge();
        }
    }
        private final class CandidateWork {

        final SearchCandidate candidate;
        final URI rootUri;
        final Visit visit;

        volatile WebPage rootPage;
        volatile WebNode completedTree;
        volatile WebNode progressTree;

        volatile boolean rootFinished;
        volatile boolean expansionFinished;

        boolean deadlineExceeded;
        boolean capacityRejected;

        CandidateWork(
                SearchCandidate candidate,
                long deadline,
                String requestId) {

            this.candidate = candidate;
            this.rootUri =
                    CrawlUrls.canonical(candidate.url());

            this.visit = new Visit(
                    rootUri == null
                            ? "unknown" : rootUri.getHost(),
                    deadline,
                    true,
                    requestId,
                    candidate.originalRank()
            );
        }

        void fetchRoot() {

            if (rootUri == null) {

                visit.record(
                        POLICY_BLOCKED, ROOT, 0, null
                );

            } else {

                rootPage = visit.fetchPage(rootUri, 0);
                if (rootPage != null) {
                    progressTree = new WebNode(rootPage, List.of());
                }
            }

            rootFinished = true;
        }

        void expandRoot() {

            if (rootPage != null) {

                completedTree =
                        visit.expandPage(rootPage, 0, tree -> progressTree = tree);
            }

            expansionFinished = true;
        }

        CrawlResult result() {

            WebNode tree = completedTree;
            if (tree == null) {
                tree = progressTree;
            }

            if (tree == null && rootPage != null) {

                tree = new WebNode(
                        rootPage, List.of()
                );
            }

            boolean partial =
                    deadlineExceeded
                    || capacityRejected
                    || !rootFinished
                    || !expansionFinished
                    || tree == null
                    || visit.partial;

            return new CrawlResult(tree, partial);
        }
    }

    private record DiagnosticKey(CrawlFailure.Reason reason,
            CrawlFailure.Stage stage, int depth, Integer httpStatus,
            boolean normalLimit) {}

    private final class Visit {

        final String host;
        final long deadline;
        final boolean ranked;
        final String requestId;
        final int originalRank;

        final Set<URI> seen = new HashSet<>();
        final Map<URI, CrawlRobots> policies = new HashMap<>();
        final Map<URI, CrawlFailure> unavailablePolicies =
                new HashMap<>();

        volatile int requests;
        volatile boolean partial;
        volatile boolean deadlineExceeded;
        volatile boolean capacityRejected;
        private final Map<DiagnosticKey, Integer> diagnostics = new LinkedHashMap<>();
        private boolean diagnosticsFlushed;

        Visit(
                String host,
                long deadline,
                boolean ranked,
                String requestId,
                int originalRank) {

            this.host = host;
            this.deadline = deadline;
            this.ranked = ranked;
            this.requestId = requestId;
            this.originalRank = originalRank;
        }

        boolean expired() {
            return clock.getAsLong() - deadline >= 0;
        }

        synchronized void record(CrawlFailure.Reason reason,
                CrawlFailure.Stage stage, int depth, Integer httpStatus) {
            recordDiagnostic(reason, stage, depth, httpStatus,
                    reason == DEPTH_LIMIT || reason == PAGE_LIMIT);
        }

        synchronized void recordDiagnostic(CrawlFailure.Reason reason,
                CrawlFailure.Stage stage, int depth, Integer httpStatus,
                boolean normalLimit) {
            if (diagnosticsFlushed) return;
            if (reason == DEADLINE_EXCEEDED) {
                if (deadlineExceeded) return;
                deadlineExceeded = true;
            }
            if (reason == CAPACITY_REJECTED) capacityRejected = true;
            if (!normalLimit || !ranked) partial = true;
            diagnostics.merge(new DiagnosticKey(reason, stage, depth,
                    httpStatus, normalLimit), 1, Integer::sum);
        }

        synchronized void flushDiagnostics() {
            if (diagnosticsFlushed) return;
            diagnosticsFlushed = true;
            for (var entry : diagnostics.entrySet()) {
                DiagnosticKey key = entry.getKey();
                var event = key.normalLimit() ? LOG.atDebug() : LOG.atInfo();
                event.addKeyValue("requestId", requestId)
                        .addKeyValue("originalRank", originalRank)
                        .addKeyValue("host", host)
                        .addKeyValue("stage", key.stage())
                        .addKeyValue("depth", key.depth())
                        .addKeyValue("reason", key.reason())
                        .addKeyValue("count", entry.getValue());
                if (key.httpStatus() != null) {
                    event.addKeyValue("httpStatus", key.httpStatus());
                }
                event.log("crawler_stop");
            }
        }

        CrawlFailure classify(IOException error) {

            if (error instanceof CrawlFailure failure) {
                return failure;
            }

            if (expired()) {
                return new CrawlFailure(DEADLINE_EXCEEDED);
            }

            if (error instanceof SocketTimeoutException) {
                return new CrawlFailure(TIMEOUT);
            }

            if (error instanceof UnknownHostException) {
                return new CrawlFailure(DNS_FAILED);
            }

            return new CrawlFailure(FETCH_FAILED);
        }

        Reply get(URI uri) throws IOException {
            if (Thread.currentThread().isInterrupted()) {
                throw new CrawlFailure(FETCH_FAILED);
            }

            if (requests >= MAX_REQUESTS) {
                throw new CrawlFailure(PAGE_LIMIT);
            }

            if (expired()) {
                throw new CrawlFailure(DEADLINE_EXCEEDED);
            }

            requests++;

            Reply reply = fetcher.get(uri, deadline);

            if (reply.bytes.length > PublicPageFetcher.MAX_BYTES) {
                throw new CrawlFailure(RESPONSE_TOO_LARGE);
            }

            if (expired()) {
                throw new CrawlFailure(DEADLINE_EXCEEDED);
            }

            return reply;
        }

        void verifyRobots(URI uri) throws IOException {

            URI robots = uri.resolve("/robots.txt");

            CrawlFailure previousFailure =
                    unavailablePolicies.get(robots);

            if (previousFailure != null) {
                throw previousFailure;
            }

            CrawlRobots policy = policies.get(robots);

            if (policy == null) {

                try {
                    Reply response = get(robots);

                    if (response.status == 404
                            || response.status == 410) {

                        policy = CrawlRobots.parse("");

                    } else if (response.status == 200
                            && response.mediaType().equals("text/plain")) {

                        policy = CrawlRobots.parse(
                                new String(
                                        response.bytes,
                                        StandardCharsets.UTF_8
                                )
                        );

                    } else {

                        throw new CrawlFailure(
                                ROBOTS_UNAVAILABLE,
                                response.status
                        );
                    }

                    policies.put(robots, policy);

                } catch (IOException e) {

                    CrawlFailure failure = classify(e);

                    unavailablePolicies.put(robots, failure);

                    throw failure;
                }
            }

            if (!policy.allows(uri)) {
                throw new CrawlFailure(ROBOTS_DENIED);
            }
        }

        WebNode node(URI uri, int depth) {

            WebPage page = fetchPage(uri, depth);

            if (page == null) {
                return null;
            }

            return expandPage(page, depth);
        }

        // Fetch one page without recursively visiting its children.
        WebPage fetchPage(URI uri, int depth) {

            CrawlFailure.Stage stage =
                    depth == 0 ? ROOT : CHILD;

            while (seen.add(uri)) {

                try {

                    verifyRobots(uri);

                } catch (IOException e) {

                    CrawlFailure failure = classify(e);

                    recordDiagnostic(failure.reason(), ROBOTS,
                            depth, failure.httpStatus(), false);

                    return null;
                }

                try {

                    Reply response = get(uri);

                    if (Set.of(301, 302, 303, 307, 308)
                            .contains(response.status)) {

                        URI next = CrawlUrls.resolve(
                                uri, response.redirect);

                        if (response.redirect.isBlank()
                                || next == null
                                || !host.equals(next.getHost())
                                || seen.contains(next)) {

                            throw new CrawlFailure(
                                    POLICY_BLOCKED,
                                    response.status
                            );
                        }

                        uri = next;
                        continue;
                    }

                    if (response.status != 200
                            || !response.mediaType()
                                    .equals("text/html")) {

                        throw new CrawlFailure(
                                HTTP_ERROR, response.status
                        );
                    }

                    return CrawlHtml.parse(
                            uri, response.html()
                    );

                } catch (IOException e) {

                    CrawlFailure failure = classify(e);

                    recordDiagnostic(failure.reason(), stage,
                            depth, failure.httpStatus(), false);

                    return null;
                }
            }

            return null;
        }

        // Expand an already fetched page into a website tree.
        WebNode expandPage(WebPage page, int depth) {
            return expandPage(page, depth, tree -> {});
        }

        boolean isUnvisitedChild(URI child) {
            return child != null && host.equals(child.getHost()) && !seen.contains(child);
        }

        WebNode expandPage(WebPage page, int depth, Consumer<WebNode> publish) {
            List<WebNode> children = new ArrayList<>();
            publish.accept(new WebNode(page, children));
            int attempts = 0;
            for (String link : page.links()) {
                URI child = CrawlUrls.canonical(link);
                if (!isUnvisitedChild(child)) continue;
                if (depth >= MAX_DEPTH) {
                    record(DEPTH_LIMIT, CHILD, depth + 1, null);
                    continue;
                }
                if (attempts >= MAX_CHILDREN || requests >= MAX_REQUESTS) {
                    record(PAGE_LIMIT, CHILD, depth + 1, null);
                    continue;
                }
                if (expired()) {
                    record(DEADLINE_EXCEEDED, CHILD, depth + 1, null);
                    break;
                }
                if (Thread.currentThread().isInterrupted()) {
                    record(FETCH_FAILED, CHILD, depth + 1, null);
                    break;
                }
                attempts++;
                WebPage childPage = fetchPage(child, depth + 1);
                if (childPage == null) continue;
                List<WebNode> previousChildren = List.copyOf(children);
                WebNode childNode = expandPage(childPage, depth + 1, childSnapshot -> {
                    List<WebNode> snapshot = new ArrayList<>(previousChildren);
                    snapshot.add(childSnapshot);
                    publish.accept(new WebNode(page, snapshot));
                });
                children.add(childNode);
                publish.accept(new WebNode(page, children));
            }
            WebNode result = new WebNode(page, children);
            publish.accept(result);
            return result;
        }
    }
}
