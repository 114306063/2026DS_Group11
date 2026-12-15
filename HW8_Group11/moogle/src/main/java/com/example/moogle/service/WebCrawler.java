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
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static com.example.moogle.service.CrawlFailure.Reason.*;
import static com.example.moogle.service.CrawlFailure.Stage.*;

@Service
public class WebCrawler {

    private static final Logger LOG =
            LoggerFactory.getLogger(WebCrawler.class);

    private static final int MAX_DEPTH = 2;
    private static final int MAX_CHILDREN = 3;
    private static final int MAX_REQUESTS = 10;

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

        int requests;
        boolean partial;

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

        void record(
                CrawlFailure.Reason reason,
                CrawlFailure.Stage stage,
                int depth,
                Integer httpStatus) {

            boolean normalLimit =
                    reason == DEPTH_LIMIT || reason == PAGE_LIMIT;

            if (!normalLimit || !ranked) {
                partial = true;
            }

            var event = normalLimit
                    ? LOG.atDebug()
                    : LOG.atInfo();

            event.addKeyValue("requestId", requestId)
                    .addKeyValue("originalRank", originalRank)
                    .addKeyValue("host", host)
                    .addKeyValue("stage", stage)
                    .addKeyValue("depth", depth)
                    .addKeyValue("reason", reason)
                    .addKeyValue("count", 1);

            if (httpStatus != null) {
                event.addKeyValue("httpStatus", httpStatus);
            }

            event.log("crawler_stop");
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

            CrawlFailure.Stage stage =
                    depth == 0 ? ROOT : CHILD;

            while (seen.add(uri)) {

                try {
                    verifyRobots(uri);

                } catch (IOException e) {

                    CrawlFailure failure = classify(e);

                    record(
                            failure.reason(), ROBOTS,
                            depth, failure.httpStatus()
                    );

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
                            || !response.mediaType().equals("text/html")) {

                        throw new CrawlFailure(
                                HTTP_ERROR, response.status
                        );
                    }

                    WebPage page =
                            CrawlHtml.parse(uri, response.html());

                    List<WebNode> children = new ArrayList<>();

                    int attempts = 0;

                    for (String link : page.links()) {

                        URI child = CrawlUrls.canonical(link);

                        if (child == null
                                || !host.equals(child.getHost())
                                || seen.contains(child)) {
                            continue;
                        }

                        if (depth >= MAX_DEPTH) {

                            record(
                                    DEPTH_LIMIT, CHILD,
                                    depth + 1, null
                            );

                            continue;
                        }

                        if (attempts >= MAX_CHILDREN
                                || requests >= MAX_REQUESTS) {

                            record(
                                    PAGE_LIMIT, CHILD,
                                    depth + 1, null
                            );

                            continue;
                        }

                        if (expired()) {

                            record(
                                    DEADLINE_EXCEEDED, CHILD,
                                    depth + 1, null
                            );

                            break;
                        }

                        attempts++;

                        WebNode childNode =
                                node(child, depth + 1);

                        if (childNode != null) {
                            children.add(childNode);
                        }
                    }

                    return new WebNode(page, children);

                } catch (IOException e) {

                    CrawlFailure failure = classify(e);

                    record(
                            failure.reason(), stage,
                            depth, failure.httpStatus()
                    );

                    return null;
                }
            }

            return null;
        }
    }
}