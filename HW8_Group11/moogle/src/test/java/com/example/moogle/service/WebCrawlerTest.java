package com.example.moogle.service;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class WebCrawlerTest {
    final String origin = "https://music.example";
    final List<String> requests = new ArrayList<>();
    final Map<String, WebCrawler.Reply> pages = new HashMap<>();
    final AtomicLong now = new AtomicLong(0);
    final WebCrawler crawler = new WebCrawler((uri, deadline) -> {
        assertEquals("music.example", uri.getHost());
        requests.add(uri.getRawPath());
        return pages.getOrDefault(uri.getRawPath(), reply(404, "text/plain", ""));
    }, now::get);

    static WebCrawler.Reply reply(int status, String type, String text) {
        return new WebCrawler.Reply(status, type, "", text.getBytes(StandardCharsets.UTF_8));
    }

    String fixture(String name) throws IOException {
        try (var in = getClass().getResourceAsStream("/crawler/" + name)) {
            return new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    void html(String path, String body) { pages.put(path, reply(200, "text/html", body)); }

    @Test void pr28QueryEvidenceComesOnlyFromTheQueenArticle() throws IOException {
        html("/queen", fixture("pr28-queen.html"));
        html("/settings", fixture("pr28-settings.html"));
        var queen = crawler.crawl(origin + "/queen");
        var settings = crawler.crawl(origin + "/settings");

        assertFalse(queen.partial());
        assertFalse(settings.partial());
        assertEquals("Queen recording notes", queen.root().page().title());
        assertEquals("Queen recorded Bohemian Rhapsody for the album A Night at the Opera.",
                queen.root().page().bodyText());
        assertEquals("Account help", settings.root().page().title());
        assertEquals("Change your profile settings.", settings.root().page().bodyText());
    }

    @Test void aboveRootLinksShareOneChildSlotWithTheRootRelativeUrl() {
        html("/albums/index", """
                <a href="../../../song">Song</a><a href="/%2E%2e/song">Alias</a>
                <a href="/song">Duplicate</a><a href="/b">B</a><a href="/c">C</a>
                """);
        html("/song", "Song");
        html("/b", "B");
        html("/c", "C");

        var result = crawler.crawl(origin + "/albums/index");
        assertEquals(List.of("/robots.txt", "/albums/index", "/song", "/b", "/c"), requests);
        assertEquals(3, result.root().children().size());
        assertFalse(result.partial());
    }

    @Test void robotsChecksTheFinalPathAfterAnAboveRootRedirect() {
        pages.put("/robots.txt", reply(200, "text/plain", "User-agent: *\nDisallow: /private"));
        pages.put("/start", new WebCrawler.Reply(302, "text/html", "../%2e%2e/private", new byte[0]));

        var result = crawler.crawl(origin + "/start");
        assertEquals(List.of("/robots.txt", "/start"), requests);
        assertNull(result.root());
        assertTrue(result.partial());
    }

    @Test void aboveRootNormalizationPreservesQueryAndLiteralDotPrefixes() {
        assertEquals(origin + "/?next=/../b", CrawlUrls.canonical(origin + "/../../..?next=/../b").toString());
        assertEquals(origin + "/", CrawlUrls.canonical(origin + "/../").toString());
        assertEquals(origin + "/..song/%2F", CrawlUrls.canonical(origin + "/../..song/%2F").toString());
    }

    @Test void unreservedEscapesDoNotConsumeExtraChildSlots() {
        html("/", """
                <a href="/%61">A</a><a href="/a">duplicate</a>
                <a href="/b">B</a><a href="/c">C</a>
                """);
        html("/a", "A");
        html("/b", "B");
        html("/c", "C");

        var result = crawler.crawl(origin);
        assertEquals(List.of("/robots.txt", "/", "/a", "/b", "/c"), requests);
        assertEquals(3, result.root().children().size());
        assertFalse(result.partial());
    }

    @Test void paddedBaseAndAnchorKeepRelativeLinksAndEncodedSpaces() {
        html("/", """
                <head><base href=" /albums/ "></head>
                <body><a href="  track%20one  ">Track</a>
                <a href=" https://other.example/ ">Other</a></body>
                """);
        html("/albums/track%20one", "Track");

        var result = crawler.crawl(origin);
        assertEquals(List.of("/robots.txt", "/", "/albums/track%20one"), requests);
        assertFalse(result.partial());
    }

    @Test void canonicalUrlsPreserveDelimitersAndDecodeOnlyOnce() {
        var uri = CrawlUrls.canonical(origin + "/%41%7e%2d%5F%2E%39%2f%2561?q=%61%26%3d%2B");
        assertEquals(origin + "/A~-_.9%2F%2561?q=a%26%3D%2B", uri.toASCIIString());
        assertEquals(uri, CrawlUrls.canonical(uri.toString()));
        assertEquals(origin + "/song", CrawlUrls.canonical(origin + "/album/%2E%2e/song").toString());
    }

    @Test void chineseLinksShareOneChildSlotAcrossEncodings() {
        html("/", """
                <a href="/歌">歌</a><a href="/%e6%ad%8c">duplicate</a>
                <a href="/b">B</a><a href="/c">C</a>
                """);
        html("/%E6%AD%8C", "song");
        html("/b", "B");
        html("/c", "C");

        var result = crawler.crawl(origin);
        assertEquals(List.of("/robots.txt", "/", "/%E6%AD%8C", "/b", "/c"), requests);
        assertEquals(3, result.root().children().size());
        assertFalse(result.partial());
        assertEquals(CrawlUrls.canonical(origin + "/?q=歌").toASCIIString(),
                CrawlUrls.canonical(origin + "/?q=%e6%ad%8c").toASCIIString());
    }

    @Test void robotsMatchesChinesePathsAndSpecificExceptionsInEitherEncoding() {
        var rules = CrawlRobots.parse("User-agent: *\nDisallow: /歌/\nAllow: /%e6%ad%8c/public$");
        assertFalse(rules.allows(URI.create(origin + "/%E6%AD%8C/private")));
        assertTrue(rules.allows(URI.create(origin + "/歌/public")));
        assertFalse(rules.allows(URI.create(origin + "/歌/public?q=1")));
        assertTrue(rules.allows(URI.create(origin + "/other?q=hello%20world")));
        var encoded = CrawlRobots.parse("User-agent: *\nDisallow: /%e6%ad%8c");
        assertFalse(encoded.allows(URI.create(origin + "/歌")));
        assertTrue(encoded.allows(URI.create(origin + "/other")));
    }

    @Test void robotsDecodesUnreservedBytesButPreservesEncodedDelimiters() {
        var rules = CrawlRobots.parse("User-agent: *\nDisallow: /admin/\nDisallow: /a%2Fb$\nDisallow: /x%2A$");
        assertFalse(rules.allows(URI.create(origin + "/%61dmin/page")));
        assertFalse(rules.allows(URI.create(origin + "/a%2fb")));
        assertTrue(rules.allows(URI.create(origin + "/a/b")));
        assertFalse(rules.allows(URI.create(origin + "/x%2a")));
        assertTrue(rules.allows(URI.create(origin + "/xyz")));
        assertTrue(rules.allows(URI.create(origin + "/%E6%AD%8C")));
    }

    @Test void malformedEscapesCannotGrantAccess() {
        assertFalse(CrawlRobots.parse("User-agent: *\nDisallow: /bad%ZZ")
                .allows(URI.create(origin + "/song")));
        assertFalse(CrawlRobots.parse("User-agent: *\nDisallow: /\nAllow: /song%")
                .allows(URI.create(origin + "/song")));
    }

    @Test void treePreservesOrderAndPartialDataAndResetsPerCandidate() throws IOException {
        pages.put("/robots.txt", reply(200, "text/plain", fixture("robots.txt")));
        html("/", fixture("root.html"));
        html("/a", "<a href='/'>Cycle</a>");
        for (int i = 0; i < 2; i++) {
            requests.clear();
            var result = crawler.crawl(origin);
            assertTrue(result.partial());
            assertEquals("Song & artist", result.root().page().title());
            assertTrue(result.root().page().bodyText().contains("歌詞"));
            assertFalse(result.root().page().bodyText().matches(".*(secret|hidden).*"));
            assertEquals(1, result.root().children().size());
            assertTrue(result.root().children().get(0).children().isEmpty());
            // Duplicate links no longer consume child attempts,
            // so /extra is now attempted.
            assertEquals(List.of("/robots.txt", "/", "/a", "/extra"), requests);
        }
    }

    @Test void limitsDepthAndTotalRequestsIncludingRobots() {
        for (String root : List.of("", "a", "b", "c")) {
            StringBuilder links = new StringBuilder();
            for (String letter : List.of("a", "b", "c")) {
                links.append("<a href='/").append(root).append(letter).append("'>song</a>");
                html("/" + root + letter, "<a href='/deeper'>more</a>");
            }
            html("/" + root, links.toString());
        }
        var result = crawler.crawl(origin);
        assertTrue(result.partial());
        assertEquals(10, requests.size());
        assertFalse(requests.contains("/deeper"));
    }

    @Test void validatesRedirectBeforeAccessAndChecksTargetRobots() {
        for (String location : List.of("https://other.example/x", "/blocked", "/")) {
            requests.clear();
            pages.put("/robots.txt", reply(200, "text/plain", "User-agent: *\nDisallow: /blocked"));
            pages.put("/", new WebCrawler.Reply(302, "", location, new byte[0]));
            var result = crawler.crawl(origin);
            assertTrue(result.partial());
            assertNull(result.root());
            assertEquals(List.of("/robots.txt", "/"), requests);
        }
        html("/final", "done");
        pages.put("/", new WebCrawler.Reply(301, "", "/final", new byte[0]));
        var ok = crawler.crawl(origin);
        assertFalse(ok.partial());
        assertEquals(origin + "/final", ok.root().page().url());
    }

    @Test void rejectsDeniedNonHtmlOversizedAndTimedOutPages() {
        for (var response : List.of(reply(403, "text/html", ""), reply(200, "image/jpeg", ""),
                new WebCrawler.Reply(200, "text/html", "", new byte[1048577]))) {
            pages.put("/", response);
            var result = crawler.crawl(origin);
            assertTrue(result.partial());
            assertNull(result.root());
        }
        var timeout = new WebCrawler((u, d) -> { throw new SocketTimeoutException(); }, now::get);
        assertNull(timeout.crawl(origin).root());
        requests.clear();
        assertNull(crawler.crawl(origin, now.get()).root());
        assertTrue(requests.isEmpty());
    }

    @Test void sharedDeadlineExpiresDuringSecondCandidateAndKeepsFirstTree() {
        AtomicLong clock = new AtomicLong();
        var worker = new WebCrawler((uri, deadline) -> {
            clock.incrementAndGet();
            if (uri.getPath().equals("/robots.txt")) return reply(404, "text/plain", "");
            return reply(200, "text/html", "<html><body>music</body></html>");
        }, clock::get);
        long commonDeadline = 4;
        assertFalse(worker.crawl(origin + "/first", commonDeadline).partial());
        var late = worker.crawl(origin + "/second", commonDeadline);
        assertNull(late.root());
        assertTrue(late.partial());
    }

    @Test void robotsFailureStopsBeforeRootAndRulesHonorBotAndSpecificPaths() {
        pages.put("/robots.txt", reply(503, "text/plain", ""));
        assertNull(crawler.crawl(origin).root());
        assertEquals(List.of("/robots.txt"), requests);
        var rules = CrawlRobots.parse("User-agent: *\nDisallow: /\nUser-agent: MoogleBot\nDisallow: /a*\nAllow: /abc$");
        assertTrue(rules.allows(URI.create(origin + "/abc")));
        assertFalse(rules.allows(URI.create(origin + "/abcd")));
        assertTrue(rules.allows(URI.create(origin + "/b")));
    }

    @Test void validatesDnsAndUrlBeforeMakingAConnection() throws Exception {
        var fetcher = new PublicPageFetcher(host -> new InetAddress[]{InetAddress.getByAddress(new byte[]{127,0,0,1})});
        var protectedCrawler = new WebCrawler(fetcher, System::nanoTime);
        for (String value : List.of(origin, "http://127.0.0.1", "file:///tmp/song", "http://user@music.example")) {
            assertNull(protectedCrawler.crawl(value).root());
        }
        for (String addr : List.of("10.0.0.1", "169.254.169.254", "100.64.1.1", "192.168.1.1", "::1")) {
            assertFalse(PublicPageFetcher.publicV4(InetAddress.getByName(addr)));
        }
        assertTrue(PublicPageFetcher.publicV4(InetAddress.getByName("93.184.215.14")));
        assertEquals(origin + "/a?track=1", CrawlUrls.canonical("HTTPS://MUSIC.EXAMPLE:443/a?track=1#top").toString());
    }
    @Test
    void duplicateAndSelfLinksDoNotConsumeChildAttempts() {
        html("/", """
                <a href='/'>Self</a>
                <a href='/a'>A</a>
                <a href='/a'>Duplicate A</a>
                <a href='/b'>B</a>
                <a href='/c'>C</a>
                """);

        html("/a", "Page A");
        html("/b", "Page B");
        html("/c", "Page C");

        var result = crawler.crawl(origin);

        assertNotNull(result.root());
        assertEquals(3, result.root().children().size());

        assertEquals(
                List.of(origin + "/a", origin + "/b", origin + "/c"),
                result.root().children().stream()
                        .map(node -> node.page().url())
                        .toList()
        );

        assertEquals(
                List.of("/robots.txt", "/", "/a", "/b", "/c"),
                requests
        );

        assertFalse(result.partial());
    }

    @Test
    void canonicalEquivalentLinksDoNotConsumeExtraAttempts() {
        html("/", """
                <a href='/a'>A</a>
                <a href='/a#top'>Fragment</a>
                <a href='/folder/../a'>Normalized path</a>
                <a href='https://MUSIC.EXAMPLE:443/a'>Same URL</a>
                <a href='/b'>B</a>
                <a href='/c'>C</a>
                """);

        html("/a", "Page A");
        html("/b", "Page B");
        html("/c", "Page C");

        var result = crawler.crawl(origin);

        assertNotNull(result.root());
        assertEquals(3, result.root().children().size());

        assertEquals(
                List.of("/robots.txt", "/", "/a", "/b", "/c"),
                requests
        );

        assertFalse(result.partial());
    }

    @Test
    void sharedChildIsFetchedOnlyOnceAcrossDifferentNodes() {
        html("/", """
                <a href='/a'>A</a>
                <a href='/b'>B</a>
                """);

        html("/a", "<a href='/shared'>Shared</a>");

        html("/b", """
                <a href='/shared'>Duplicate shared</a>
                <a href='/x'>X</a>
                <a href='/y'>Y</a>
                <a href='/z'>Z</a>
                """);

        html("/shared", "Shared page");
        html("/x", "Page X");
        html("/y", "Page Y");
        html("/z", "Page Z");

        var result = crawler.crawl(origin);

        assertNotNull(result.root());
        assertEquals(2, result.root().children().size());
        assertEquals(1,
                Collections.frequency(requests, "/shared"));

        var secondChild = result.root().children().get(1);

        assertEquals(3, secondChild.children().size());

        assertEquals(
                List.of(origin + "/x", origin + "/y", origin + "/z"),
                secondChild.children().stream()
                        .map(node -> node.page().url())
                        .toList()
        );

        assertFalse(result.partial());
    }

    @Test
    void linksBackToRootDoNotCreateCycles() {
        html("/", "<a href='/a'>A</a>");

        html("/a", """
                <a href='/'>Back to root</a>
                <a href='/a'>Self</a>
                """);

        var result = crawler.crawl(origin);

        assertNotNull(result.root());
        assertEquals(1, result.root().children().size());
        assertTrue(result.root().children().get(0)
                .children().isEmpty());

        assertEquals(
                List.of("/robots.txt", "/", "/a"),
                requests
        );

        assertFalse(result.partial());
    }

    @Test
    void failedUniqueChildStillConsumesOneAttempt() {
        html("/", """
                <a href='/missing'>Missing</a>
                <a href='/missing'>Duplicate missing</a>
                <a href='/a'>A</a>
                <a href='/b'>B</a>
                <a href='/c'>C</a>
                """);

        html("/a", "Page A");
        html("/b", "Page B");
        html("/c", "Page C");

        var result = crawler.crawl(origin);

        assertNotNull(result.root());
        assertTrue(result.partial());
        assertEquals(2, result.root().children().size());

        assertEquals(
                List.of("/robots.txt", "/", "/missing", "/a", "/b"),
                requests
        );

        assertFalse(requests.contains("/c"));
    }

    @Test
    void distinctChildrenPreserveHtmlOrderAndAttemptLimit() {
        html("/", """
                <a href='/c'>C</a>
                <a href='/a'>A</a>
                <a href='/b'>B</a>
                <a href='/d'>D</a>
                """);

        html("/a", "Page A");
        html("/b", "Page B");
        html("/c", "Page C");
        html("/d", "Page D");

        var result = crawler.crawl(origin);

        assertNotNull(result.root());
        assertEquals(3, result.root().children().size());

        assertEquals(
                List.of(origin + "/c", origin + "/a", origin + "/b"),
                result.root().children().stream()
                        .map(node -> node.page().url())
                        .toList()
        );

        assertEquals(
                List.of("/robots.txt", "/", "/c", "/a", "/b"),
                requests
        );
    }
    @Test
    void rankedCrawlDoesNotMarkChildLimitAsPartial() {
        html("/", """
                <a href='/a'>A</a>
                <a href='/b'>B</a>
                <a href='/c'>C</a>
                <a href='/d'>D</a>
                """);

        for (String path : List.of("/a", "/b", "/c", "/d")) {
            html(path, "Music");
        }

        var result = crawler.crawlRanked(
                origin, Long.MAX_VALUE, "test-request", 1);

        assertNotNull(result.root());
        assertFalse(result.partial());
        assertEquals(3, result.root().children().size());
        assertFalse(requests.contains("/d"));
    }

    @Test
    void rankedCrawlDoesNotMarkDepthLimitAsPartial() {
        html("/", "<a href='/a'>A</a>");
        html("/a", "<a href='/b'>B</a>");
        html("/b", "<a href='/c'>C</a>");
        html("/c", "Too deep");

        var result = crawler.crawlRanked(
                origin, Long.MAX_VALUE, "test-request", 1);

        assertNotNull(result.root());
        assertFalse(result.partial());
        assertFalse(requests.contains("/c"));
    }

    @Test
    void rankedCrawlMarksFailedChildAsPartial() {
        html("/", "<a href='/missing'>Missing</a>");

        var result = crawler.crawlRanked(
                origin, Long.MAX_VALUE, "test-request", 1);

        assertNotNull(result.root());
        assertTrue(result.partial());
        assertTrue(result.root().children().isEmpty());
    }

    @Test
    void rankedCrawlMarksDeniedRobotsAsPartial() {
        pages.put(
                "/robots.txt",
                reply(200, "text/plain",
                        "User-agent: *\nDisallow: /")
        );

        var result = crawler.crawlRanked(
                origin, Long.MAX_VALUE, "test-request", 1);

        assertNull(result.root());
        assertTrue(result.partial());

        assertEquals(List.of("/robots.txt"), requests);
    }

    @Test
    void rankedCrawlMarksUnavailableRobotsAsPartial() {
        pages.put(
                "/robots.txt",
                reply(503, "text/plain", "")
        );

        var result = crawler.crawlRanked(
                origin, Long.MAX_VALUE, "test-request", 1);

        assertNull(result.root());
        assertTrue(result.partial());

        assertEquals(List.of("/robots.txt"), requests);
    }

    @Test
    void rankedCrawlMarksExpiredDeadlineAsPartial() {
        var result = crawler.crawlRanked(
                origin, now.get(), "test-request", 1);

        assertNull(result.root());
        assertTrue(result.partial());
        assertTrue(requests.isEmpty());
    }

    @Test
    void fetcherClassifiesCurlFailures() {
        long future = System.nanoTime()
                + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);

        assertEquals(
                CrawlFailure.Reason.DNS_FAILED,
                PublicPageFetcher.classifyExitCode(6, future).reason()
        );

        assertEquals(
                CrawlFailure.Reason.TIMEOUT,
                PublicPageFetcher.classifyExitCode(28, future).reason()
        );

        assertEquals(
                CrawlFailure.Reason.RESPONSE_TOO_LARGE,
                PublicPageFetcher.classifyExitCode(63, future).reason()
        );

        assertEquals(
                CrawlFailure.Reason.FETCH_FAILED,
                PublicPageFetcher.classifyExitCode(7, future).reason()
        );

        assertEquals(
                CrawlFailure.Reason.DEADLINE_EXCEEDED,
                PublicPageFetcher.classifyExitCode(
                        28, System.nanoTime()).reason()
        );
    }
        @Test
    void rankedCrawlDoesNotMarkRequestLimitAsPartial() {
        html("/", """
                <a href='/a'>A</a>
                <a href='/b'>B</a>
                <a href='/c'>C</a>
                """);

        for (String parent : List.of("a", "b", "c")) {
            StringBuilder links = new StringBuilder();

            for (int i = 1; i <= 3; i++) {
                String path = "/" + parent + i;

                links.append("<a href='")
                        .append(path)
                        .append("'>Music</a>");

                html(path, "Music page");
            }

            html("/" + parent, links.toString());
        }

        var result = crawler.crawlRanked(
                origin, Long.MAX_VALUE, "test-request", 1);

        assertNotNull(result.root());
        assertFalse(result.partial());
        assertEquals(10, requests.size());
    }

    @Test
    void legacyAndRankedCrawlPreserveDifferentPartialRules() {
        html("/", """
                <a href='/a'>A</a>
                <a href='/b'>B</a>
                <a href='/c'>C</a>
                <a href='/d'>D</a>
                """);

        for (String path : List.of("/a", "/b", "/c", "/d")) {
            html(path, "Music");
        }

        var legacy = crawler.crawl(origin);

        requests.clear();

        var ranked = crawler.crawlRanked(
                origin, Long.MAX_VALUE, "test-request", 1);

        assertTrue(legacy.partial());
        assertFalse(ranked.partial());

        assertEquals(legacy.root(), ranked.root());
    }

    @Test
    void rankedCrawlPreservesRootWhenChildDeadlineExpires() {
        AtomicLong clock = new AtomicLong(0);

        var worker = new WebCrawler((uri, deadline) -> {
            String path = uri.getPath();

            if (path.equals("/robots.txt")) {
                return reply(404, "text/plain", "");
            }

            if (path.equals("/")) {
                return reply(
                        200, "text/html",
                        "<a href='/a'>A</a>"
                );
            }

            clock.set(deadline);

            return reply(200, "text/html", "Music");

        }, clock::get);

        var result = worker.crawlRanked(
                origin, 100, "test-request", 1);

        assertNotNull(result.root());
        assertTrue(result.partial());
        assertTrue(result.root().children().isEmpty());
    }

    @Test void nestedSongKeepsProseOnceAndPreservesDiscoveryLinks() throws IOException {
        html("/", fixture("song.html"));
        var page = crawler.crawl(origin).root().page();
        assertEquals("Queen & Opera", page.title());
        assertEquals("Bohemian Rhapsody\nQueen 樂團", page.bodyText());
        assertEquals(List.of(origin + "/other"), page.links());
    }

    @Test void settingsCannotMatchThroughRecommendationsOrNavigation() throws IOException {
        html("/", fixture("settings.html"));
        assertEquals("Settings", crawler.crawl(origin).root().page().bodyText());
    }

    @Test void shortIntroIncludesAdjacentProse() {
        html("/", "<main>Intro</main><div><p>First paragraph</p><p>Second paragraph</p></div>");
        assertEquals("Intro\nFirst paragraph\nSecond paragraph", crawler.crawl(origin).root().page().bodyText());
    }

    @Test void shortMetadataAndIncompleteDivPagesRemainUsable() {
        html("/", "<div role='main' class='radio-lyrics'>歌手 Queen</div><div>Other</div>");
        assertEquals("歌手 Queen", crawler.crawl(origin).root().page().bodyText());
        html("/", "<div>Album</div><div>Album</div><div>Opera");
        assertEquals("Album\nOpera", crawler.crawl(origin).root().page().bodyText());
    }

    @Test void missingBodyCannotBecomeAScoredPage() {
        for (String empty : List.of("", "<title>Queen</title><div id='app'></div><script>load()</script>")) {
            html("/", empty);
            var result = crawler.crawl(origin);
            assertNull(result.root());
            assertTrue(result.partial());
        }
    }

    @Test void decodedBodyLimitExcludesCurlMetadataButRejectsOneExtraByte() throws IOException {
        String metadata = "\n200\ntext/html\n\n";
        String body = "x".repeat(PublicPageFetcher.MAX_BYTES);
        var reply = PublicPageFetcher.parseReply((body + metadata).getBytes(StandardCharsets.UTF_8));
        assertEquals(PublicPageFetcher.MAX_BYTES, reply.bytes().length);
        var failure = assertThrows(CrawlFailure.class, () ->
                PublicPageFetcher.parseReply((body + "x" + metadata).getBytes(StandardCharsets.UTF_8)));
        assertEquals(CrawlFailure.Reason.RESPONSE_TOO_LARGE, failure.reason());
    }
}
