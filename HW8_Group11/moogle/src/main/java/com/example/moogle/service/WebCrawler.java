package com.example.moogle.service;

import com.example.moogle.model.*;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

@Service
public class WebCrawler {
    record Reply(int status, String type, String redirect, byte[] bytes) {
        String mediaType() { return type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT); }

        String html() throws IOException {
            Charset charset = StandardCharsets.UTF_8;
            for (String parameter : type.split(";")) {
                String[] pair = parameter.trim().split("=", 2);
                if (pair.length == 2 && pair[0].trim().equalsIgnoreCase("charset")) {
                    try {
                        charset = Charset.forName(pair[1].trim().replace("\"", ""));
                    } catch (IllegalArgumentException e) {
                        throw new IOException("Unknown encoding");
                    }
                }
            }
            return new String(bytes, charset);
        }
    }
    interface Fetcher { Reply get(URI uri, long deadline) throws IOException; }
    private final Fetcher fetcher;
    private final LongSupplier clock;

    public WebCrawler() { this(new PublicPageFetcher(), System::nanoTime); }

    WebCrawler(Fetcher fetcher, LongSupplier clock) {
        this.fetcher = fetcher;
        this.clock = clock;
    }

    public CrawlResult crawl(String url) {
        return crawl(url, clock.getAsLong() + TimeUnit.SECONDS.toNanos(30));
    }

    // Ranker (same package) can pass one System.nanoTime deadline for all candidates.
    CrawlResult crawl(String url, long deadline) {
        URI root = CrawlUrls.canonical(url);
        if (root == null) return new CrawlResult(null, true);
        var visit = new Visit(root.getHost(), deadline);
        WebNode node = visit.node(root, 0);
        return new CrawlResult(node, visit.partial || node == null);
    }

    private final class Visit {
        final String host;
        final long deadline;
        final Set<URI> seen = new HashSet<>();
        final Map<URI, CrawlRobots> policies = new HashMap<>();
        int requests;
        boolean partial;

        Visit(String host, long deadline) { this.host = host; this.deadline = deadline; }

        Reply get(URI uri) throws IOException {
            if (requests >= 10 || clock.getAsLong() - deadline >= 0) throw new IOException("Budget");
            requests++;
            Reply reply = fetcher.get(uri, deadline);
            if (reply.bytes.length > PublicPageFetcher.MAX_BYTES || clock.getAsLong() - deadline >= 0) {
                throw new IOException("Budget");
            }
            return reply;
        }

        boolean permitted(URI uri) throws IOException {
            URI robots = uri.resolve("/robots.txt");
            CrawlRobots policy = policies.get(robots);
            if (policy == null) {
                Reply response = get(robots);
                if (response.status == 404 || response.status == 410) policy = CrawlRobots.parse("");
                else if (response.status == 200 && response.mediaType().equals("text/plain")) {
                    policy = CrawlRobots.parse(new String(response.bytes, StandardCharsets.UTF_8));
                } else {
                    // Inaccessible, redirected or unexpected robots responses fail closed.
                    policy = CrawlRobots.parse("User-agent: *\nDisallow: /");
                }
                policies.put(robots, policy);
            }
            return policy.allows(uri);
        }

        WebNode node(URI uri, int depth) {
            try {
                while (seen.add(uri)) {
                    if (!permitted(uri)) throw new IOException("Robots policy");
                    Reply response = get(uri);
                    if (Set.of(301, 302, 303, 307, 308).contains(response.status)) {
                        URI next = CrawlUrls.resolve(uri, response.redirect);
                        if (response.redirect.isBlank() || next == null || !host.equals(next.getHost()) || seen.contains(next)) {
                            throw new IOException("Redirect rejected");
                        }
                        uri = next;
                        continue;
                    }
                    if (response.status != 200 || !response.mediaType().equals("text/html")) {
                        throw new IOException("Page unavailable");
                    }
                    WebPage page = CrawlHtml.parse(uri, response.html());
                    List<WebNode> children = new ArrayList<>();
                                        int attempts = 0;
                    for (String link : page.links()) {
                        URI child = CrawlUrls.canonical(link);

                        // Ignore invalid, external, self and previously visited links.
                        if (child == null || !host.equals(child.getHost())
                                || seen.contains(child)) {
                            continue;
                        }

                        // Preserve the existing crawl limits and partial behavior.
                        if (depth == 2 || attempts >= 3 || requests >= 10
                                || clock.getAsLong() - deadline >= 0) {
                            partial = true;
                            continue;
                        }

                        // Only a new eligible child consumes an attempt.
                        attempts++;

                        WebNode childNode = node(child, depth + 1);
                        if (childNode != null) children.add(childNode);
                    }
                    return new WebNode(page, children);
                }
            } catch (IOException e) {
                partial = true;
            }
            return null;
        }
    }
}
