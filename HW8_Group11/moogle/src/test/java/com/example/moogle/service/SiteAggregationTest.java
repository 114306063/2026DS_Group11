package com.example.moogle.service;

import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.SubPageScore;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** D-owned tests: fixed trees and offline A-to-D fixtures, no external requests. */
class SiteAggregationTest {
    private static final double EPS = 1e-9;
    private static final String ORIGIN = "https://music.example";
    private final SiteRanker ranker = new SiteRanker(mock(PageRanker.class));

    @Test
    void requestedMultilevelCaseExposesAllAvailableStatisticsInOneDfs() {
        WebNode root = node("root", 80,
                node("a", 40, node("a1", 20)), node("b", 0));
        List<String> calls = new ArrayList<>();
        var a = ranker.inspectRankedTree(root, page -> {
            calls.add(page.url());
            return numericScore(page);
        });
        eq(105, a.rawWeightedSum());
        eq(210, a.legacyRawWeightedSum());
        eq(2.25, a.validWeightSum());
        eq(80, a.rootScore());
        eq(25, a.validDescendantWeightedSum());
        eq(1.25, a.validDescendantWeightSum());
        eq(105 / 2.25, a.normalizedSiteScore());
        assertEquals(4, a.validPageCount());
        assertEquals(2, a.maxDepth());
        assertTrue(a.failedPageCount().isEmpty());
        assertEquals(List.of(ORIGIN + "/root", ORIGIN + "/a",
                ORIGIN + "/a1", ORIGIN + "/b"), calls);
        assertEquals(List.of(1, 2, 1), a.rankedScore().formalScore().subPages()
                .stream().map(SubPageScore::depth).toList());
        assertEquals(ranker.scoreRankedTree(root, SiteAggregationTest::numericScore),
                a.rankedScore());
        eq(160, a.rankedScore().formalScore().rootPageScore());
        eq(68, a.fixedRootScore());
        eq(56, a.minimumRootScore(0.6));
    }

    @Test
    void rootOnlyAndAllChildrenFailedHaveTheSameValidWeightButDifferentPartial() {
        WebNode root = node("root", 80);
        var complete = new CrawlResult(root, false);
        var partial = new CrawlResult(root, true);
        assertNotEquals(complete.partial(), partial.partial());
        for (var crawl : List.of(complete, partial)) {
            var a = stats(crawl.root());
            eq(80, a.normalizedSiteScore());
            eq(80, a.fixedRootScore());
            eq(80, a.minimumRootScore(0.8));
            eq(1, a.validWeightSum());
            eq(0, a.validDescendantWeightSum());
            eq(0, a.validDescendantWeightedSum());
            assertEquals(1, a.validPageCount());
            assertEquals(0, a.maxDepth());
            assertTrue(a.failedPageCount().isEmpty());
        }
    }

    @Test
    void formalZeroAndMissingChildAreNotEquivalent() {
        var zero = stats(node("root", 80, node("a", 40, node("a1", 20)), node("b", 0)));
        var missing = stats(node("root", 80, node("a", 40, node("a1", 20))));
        eq(zero.rawWeightedSum(), missing.rawWeightedSum());
        eq(2.25, zero.validWeightSum());
        eq(1.75, missing.validWeightSum());
        eq(60, missing.normalizedSiteScore());
        assertEquals(4, zero.validPageCount());
        assertEquals(3, missing.validPageCount());
        var zeroRoot = stats(node("zero", 0));
        eq(1, zeroRoot.validWeightSum());
        eq(0, zeroRoot.normalizedSiteScore());
        assertEquals(1, zeroRoot.validPageCount());
    }

    @Test
    void sameRelevanceRemainsConstantAcrossDifferentTreeSizes() {
        for (int count : new int[]{0, 1, 3, 50}) {
            var a = stats(node("root", 60, children(count, 60)));
            eq(60, a.normalizedSiteScore());
            eq(60, a.fixedRootScore());
            eq(60, a.minimumRootScore(0.7));
            eq(1 + count * 0.5, a.validWeightSum());
            eq(120 + count * 60, a.legacyRawWeightedSum());
            assertEquals(count + 1, a.validPageCount());
        }
    }

    @Test
    void manyLowOrHighChildrenCannotInflateBeyondPageRelevanceRange() {
        var low = stats(node("root", 90, children(50, 20)));
        var high = stats(node("root", 20, children(50, 90)));
        eq(590.0 / 26, low.normalizedSiteScore());
        eq(2270.0 / 26, high.normalizedSiteScore());
        eq(76, low.fixedRootScore());
        eq(34, high.fixedRootScore());
        eq(62, low.minimumRootScore(0.6));
        eq(48, high.minimumRootScore(0.6));
    }

    @Test
    void minimumRootWeightNeverReducesNaturalRootShare() {
        var a = stats(node("root", 80, node("child", 20)));
        eq(60, a.normalizedSiteScore());
        eq(60, a.minimumRootScore(0));
        eq(60, a.minimumRootScore(0.6));
        eq(68, a.fixedRootScore());
        eq(68, a.minimumRootScore(0.8));
        eq(80, a.minimumRootScore(1));
        for (double invalid : new double[]{-0.01, 1.01, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> a.minimumRootScore(invalid));
        }
    }

    @Test
    void negativeRelevanceRetainsWeightAndIsNotTreatedAsFailure() {
        var a = stats(node("root", 0, node("negative", -30)));
        eq(-15, a.rawWeightedSum());
        eq(1.5, a.validWeightSum());
        eq(-10, a.normalizedSiteScore());
        eq(-6, a.fixedRootScore());
        eq(-6, a.minimumRootScore(0.8));
        assertEquals(2, a.validPageCount());
    }

    @Test
    void missingRootAndInvalidScorerKeepExistingFailureContract() {
        var missing = new CrawlResult(null, true);
        assertThrows(IllegalArgumentException.class, () -> stats(missing.root()));
        var root = node("root", 80, node("child", 0));
        assertThrows(IllegalArgumentException.class, () -> ranker.inspectRankedTree(root,
                page -> page.url().endsWith("child") ? null : numericScore(page)));
        assertThrows(IllegalArgumentException.class, () -> ranker.inspectRankedTree(root,
                page -> new PageRelevance(null, 0, 0, 0, false, false)));
        assertThrows(IllegalArgumentException.class, () -> ranker.inspectRankedTree(root,
                page -> new PageRelevance(0.0, 0, 0, Double.NaN, false, false)));
    }

    @Test
    void realCrawlerTreeKeepsSuccessfulZeroAndOmitsFailedChild() {
        var web = new FixtureWeb();
        web.html("/", "Root music", "/zero", "/missing");
        web.html("/zero", "Unrelated page");
        CrawlResult crawl = web.crawl();
        assertTrue(crawl.partial());
        var a = ranker.inspectRankedTree(crawl.root(), page ->
                relevance(page.url().endsWith("/zero") ? 0 : 80));
        assertEquals(2, a.validPageCount());
        eq(1.5, a.validWeightSum());
        eq(80 / 1.5, a.normalizedSiteScore());
        assertTrue(a.failedPageCount().isEmpty());
    }

    @Test
    void canonicalLinksAndSharedChildrenBecomeOneNodeButQueriesStayDistinct() {
        var web = new FixtureWeb();
        web.html("/", "Root music", "/a", "/a#section", "/a", "/b");
        web.html("/a", "Song A", "/", "/track?q=1");
        web.html("/b", "Song B", "/track?q=1", "/track?q=2");
        web.html("/track?q=1", "First track");
        web.html("/track?q=2", "Second track");
        var crawl = web.crawl();
        assertFalse(crawl.partial());
        var a = ranker.inspectRankedTree(crawl.root(), page -> relevance(60));
        assertEquals(5, a.validPageCount());
        assertEquals(2, a.maxDepth());
        eq(2.5, a.validWeightSum());
        eq(60, a.normalizedSiteScore());
        assertEquals(List.of("/robots.txt", "/", "/a", "/track?q=1", "/b", "/track?q=2"),
                web.requests);
        assertEquals(List.of(ORIGIN + "/a", ORIGIN + "/track?q=1",
                        ORIGIN + "/b", ORIGIN + "/track?q=2"),
                a.rankedScore().formalScore().subPages().stream().map(SubPageScore::url).toList());
    }

    @Test
    void redirectAliasesDoNotProduceDuplicateScores() {
        var web = new FixtureWeb();
        web.html("/", "Root music", "/alias1", "/alias2", "/final");
        web.redirect("/alias1", "/final");
        web.redirect("/alias2", "/final");
        web.html("/final", "Final page");
        var crawl = web.crawl();
        // Current A policy marks a selected redirect into seen as POLICY_BLOCKED.
        assertTrue(crawl.partial());
        AtomicInteger calls = new AtomicInteger();
        var a = ranker.inspectRankedTree(crawl.root(), page -> {
            calls.incrementAndGet();
            return relevance(60);
        });
        assertEquals(2, calls.get());
        assertEquals(2, a.validPageCount());
        eq(1.5, a.validWeightSum());
        assertEquals(ORIGIN + "/final", a.rankedScore().formalScore().subPages().get(0).url());
        assertEquals(List.of("/robots.txt", "/", "/alias1", "/final", "/alias2"), web.requests);
    }

    @Test
    void actualCrawlerLimitsDepthFanoutAndHttpRequestsBeforeAggregation() {
        var web = new FixtureWeb();
        web.html("/", "Root music", "/a", "/b", "/c", "/d");
        for (String branch : List.of("a", "b", "c", "d")) {
            web.html("/" + branch, "Music branch", "/" + branch + "1", "/" + branch + "2",
                    "/" + branch + "3", "/" + branch + "4");
            for (int i = 1; i <= 4; i++) {
                web.html("/" + branch + i, "Music leaf", "/too-deep");
            }
        }
        var crawl = web.crawl();
        assertFalse(crawl.partial());
        assertEquals(10, web.requests.size());
        assertFalse(web.requests.contains("/a4"));
        assertFalse(web.requests.contains("/too-deep"));
        var a = ranker.inspectRankedTree(crawl.root(), page -> relevance(60));
        assertEquals(9, a.validPageCount());
        assertEquals(2, a.maxDepth());
        assertTrue(crawl.root().children().size() <= 3);
        eq(60, a.normalizedSiteScore());
    }

    private SiteRanker.Aggregation stats(WebNode root) {
        return ranker.inspectRankedTree(root, SiteAggregationTest::numericScore);
    }

    private static PageRelevance numericScore(WebPage page) {
        return relevance(Double.parseDouble(page.title()));
    }

    private static PageRelevance relevance(double score) {
        // Separate legacy and common-scale values to catch accidental mixing.
        return new PageRelevance(score * 2, 0, 0, score, false, score != 0);
    }

    private static WebNode node(String path, int score, WebNode... children) {
        return new WebNode(new WebPage(ORIGIN + "/" + path, String.valueOf(score), "", List.of()),
                List.of(children));
    }

    private static WebNode[] children(int count, int score) {
        WebNode[] result = new WebNode[count];
        for (int i = 0; i < count; i++) result[i] = node("child" + i, score);
        return result;
    }

    private static void eq(double expected, double actual) {
        assertEquals(expected, actual, EPS);
    }

    private static final class FixtureWeb {
        final Map<String, WebCrawler.Reply> pages = new HashMap<>();
        final List<String> requests = new ArrayList<>();
        final WebCrawler crawler = new WebCrawler((uri, deadline) -> {
            assertEquals("music.example", uri.getHost());
            String key = resource(uri);
            requests.add(key);
            return pages.getOrDefault(key, new WebCrawler.Reply(404, "text/plain", "", new byte[0]));
        }, () -> 0L);

        private static String resource(URI uri) {
            return uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        }

        void html(String path, String text, String... links) {
            StringBuilder html = new StringBuilder("<html><head><title>")
                    .append(text).append("</title></head><body><main><p>")
                    .append(text).append("</p></main>");
            for (String link : links) html.append("<a href='").append(link).append("'>Link</a>");
            html.append("</body></html>");
            pages.put(path, new WebCrawler.Reply(200, "text/html", "",
                    html.toString().getBytes(StandardCharsets.UTF_8)));
        }

        void redirect(String path, String target) {
            pages.put(path, new WebCrawler.Reply(302, "text/html", target, new byte[0]));
        }

        CrawlResult crawl() {
            return crawler.crawlRanked(ORIGIN, Long.MAX_VALUE, "d-p2-fixture", 1);
        }
    }
}
