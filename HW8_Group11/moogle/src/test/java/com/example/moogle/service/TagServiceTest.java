package com.example.moogle.service;

import com.example.moogle.model.SubPageScore;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Uses in-memory CSV data, so it needs neither the real file nor B's branch. */
class TagServiceTest {
    private static final String LYRICS = "歌詞網站";
    private static final String STREAMING = "串流平台";
    private static final String ENCYCLOPEDIA = "音樂百科";
    private static final String COMPLETE = "內容完整";

    private static final String DATA = "host,tag\n"
            + "genius.com,歌詞網站\n"
            + "spotify.com,串流平台\n"
            + "music.apple.com,串流平台\n"
            + "musicbrainz.org,音樂百科\n";

    private static TagService service(String csv) {
        return new TagService(() -> new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
    }

    private static SubPageScore sub(double score) {
        return new SubPageScore("page", "https://other.example/page", 1, score);
    }

    private static List<String> tags(TagService service, String url) {
        return service.getTags(url, true, false, List.of());
    }

    @Test
    void matchesExactHostsAndTheirSubdomains() {
        var service = service(DATA);

        assertThat(tags(service, "https://genius.com/song")).containsExactly(LYRICS);
        assertThat(tags(service, "https://www.genius.com/song")).containsExactly(LYRICS);
        assertThat(tags(service, "https://open.spotify.com/track/1")).containsExactly(STREAMING);
        assertThat(tags(service, "https://music.apple.com/tw/album/x")).containsExactly(STREAMING);
        assertThat(tags(service, "https://musicbrainz.org/artist/1")).containsExactly(ENCYCLOPEDIA);
    }

    @Test
    void lookalikeAndParentHostsDoNotMatch() {
        var service = service(DATA);

        assertThat(tags(service, "https://fakegenius.com/")).isEmpty();
        assertThat(tags(service, "https://genius.com.evil.example/")).isEmpty();
        assertThat(tags(service, "https://notspotify.com/")).isEmpty();
        assertThat(tags(service, "https://genius.com@evil.example/")).isEmpty();
        // Only music.apple.com is listed; its parent domain is not.
        assertThat(tags(service, "https://apple.com/")).isEmpty();
    }

    @Test
    void hostMatchingIgnoresCase() {
        assertThat(tags(service(DATA), "HTTPS://WWW.GENIUS.COM/Song")).containsExactly(LYRICS);
    }

    @Test
    void nonHttpOrMalformedUrlsGetNoDomainTagAndDoNotThrow() {
        var service = service(DATA);

        for (String url : Arrays.asList("ftp://genius.com/x", "javascript:alert(1)", "not a url", "",
                "https://", "genius.com", null)) {
            assertThat(tags(service, url)).as("url=%s", url).isEmpty();
        }
    }

    @Test
    void unscoredCandidatesStillGetDomainTags() {
        assertThat(service(DATA).getTags("https://genius.com/song", false, true, List.of()))
                .containsExactly(LYRICS);
    }

    @Test
    void contentCompleteNeedsScoredNonPartialAndAPositiveSubPage() {
        var service = service(DATA);
        String unlisted = "https://other.example/";

        assertThat(service.getTags(unlisted, true, false, List.of(sub(8)))).containsExactly(COMPLETE);
        assertThat(service.getTags(unlisted, true, false, List.of(sub(-3), sub(2)))).containsExactly(COMPLETE);

        assertThat(service.getTags(unlisted, true, false, List.of(sub(0)))).isEmpty();
        assertThat(service.getTags(unlisted, true, false, List.of(sub(-3)))).isEmpty();
        assertThat(service.getTags(unlisted, true, false, List.of())).isEmpty();
        assertThat(service.getTags(unlisted, true, false, null)).isEmpty();
        assertThat(service.getTags(unlisted, true, true, List.of(sub(8)))).isEmpty();
        assertThat(service.getTags(unlisted, false, false, List.of(sub(8)))).isEmpty();
    }

    @Test
    void domainTagComesBeforeContentComplete() {
        assertThat(service(DATA).getTags("https://genius.com/song", true, false, List.of(sub(8))))
                .containsExactly(LYRICS, COMPLETE);
    }

    @Test
    void keepsContractOrderAndAtMostThreeTags() {
        var service = service("host,tag\n"
                + "example.com,音樂百科\n"
                + "a.example.com,串流平台\n"
                + "b.a.example.com,歌詞網站\n");

        // Three domain tags already fill the limit, so the completeness tag is dropped.
        assertThat(service.getTags("https://b.a.example.com/", true, false, List.of(sub(8))))
                .containsExactly(LYRICS, STREAMING, ENCYCLOPEDIA);
    }

    @Test
    void sameTagFromSeveralMatchingHostsAppearsOnce() {
        var service = service("host,tag\nexample.com,串流平台\na.example.com,串流平台\n");

        assertThat(tags(service, "https://a.example.com/")).containsExactly(STREAMING);
    }

    @Test
    void acceptsUtf8BomBlankLinesAndMixedCaseHosts() {
        var service = service("\uFEFFhost,tag\n\n GENIUS.com ,歌詞網站\n  \n");

        assertThat(tags(service, "https://genius.com/x")).containsExactly(LYRICS);
    }

    @Test
    void invalidCsvIsRejectedAsAWholeWithoutThrowing() {
        String valid = "genius.com,歌詞網站\n";
        List<String> invalidFiles = List.of(
                "wrong,tag\n" + valid,
                "host,tag\n" + valid + "nodot,歌詞網站\n",
                "host,tag\n" + valid + "spotify.com,unknown\n",
                "host,tag\n" + valid + "spotify.com\n",
                "host,tag\n" + valid + "\"a.com\",歌詞網站\n",
                "host,tag\n" + valid + "genius.com,串流平台\n",
                "host,tag\n",
                "");

        for (String csv : invalidFiles) {
            // The valid genius.com row must not survive: tags are all-or-nothing, and the
            // completeness tag still works.
            assertThat(service(csv).getTags("https://genius.com/x", true, false, List.of(sub(1))))
                    .as("csv=%s", csv).containsExactly(COMPLETE);
        }
    }

    @Test
    void missingResourceOrUnreadableDataDoesNotThrow() {
        var missing = new TagService(() -> null);
        assertThat(tags(missing, "https://genius.com/x")).isEmpty();

        var failing = new TagService(() -> {
            throw new IllegalStateException("boom");
        });
        assertThat(tags(failing, "https://genius.com/x")).isEmpty();

        var notUtf8 = new TagService(() -> new ByteArrayInputStream(new byte[] {(byte) 0xC3, (byte) 0x28}));
        assertThat(tags(notUtf8, "https://genius.com/x")).isEmpty();
    }

    @Test
    void loadsTheResourceOnlyOnceEvenWhenItFails() {
        var goodLoads = new AtomicInteger();
        var good = new TagService(() -> {
            goodLoads.incrementAndGet();
            return new ByteArrayInputStream(DATA.getBytes(StandardCharsets.UTF_8));
        });
        tags(good, "https://genius.com/a");
        tags(good, "https://spotify.com/b");
        assertThat(goodLoads).hasValue(1);

        var badLoads = new AtomicInteger();
        var bad = new TagService(() -> {
            badLoads.incrementAndGet();
            return null;
        });
        tags(bad, "https://genius.com/a");
        tags(bad, "https://spotify.com/b");
        assertThat(badLoads).hasValue(1);
    }

    @Test
    void returnedTagListCannotBeModified() {
        var result = tags(service(DATA), "https://genius.com/x");

        assertThatThrownBy(() -> result.add("x")).isInstanceOf(UnsupportedOperationException.class);
    }
}