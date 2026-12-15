package com.example.moogle.service;

import com.example.moogle.model.SubPageScore;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RankedTagServiceTest {

    private static final String LYRICS = "歌詞網站";
    private static final String STREAMING = "串流平台";
    private static final String ENCYCLOPEDIA = "音樂百科";

    private static final String LEGACY_COMPLETE =
            "內容完整";

    private static final String RANKED_COMPLETE =
            "爬取範圍內成功";

    private static final String DATA =
            "host,tag\n"
            + "genius.com,歌詞網站\n"
            + "spotify.com,串流平台\n"
            + "music.apple.com,串流平台\n"
            + "musicbrainz.org,音樂百科\n";

    private static TagService service(String csv) {

        return new TagService(
                () -> new ByteArrayInputStream(
                        csv.getBytes(StandardCharsets.UTF_8)
                )
        );
    }

    private static SubPageScore sub(double score) {

        return new SubPageScore(
                "Music page",
                "https://music.example/child",
                1,
                score
        );
    }

    @Test
    void rankedAndLegacyUseDifferentCompletenessLabels() {

        var service = service(DATA);

        String url = "https://genius.com/song";

        assertEquals(
                List.of(LYRICS, LEGACY_COMPLETE),
                service.getTags(
                        url, true, false, List.of(sub(8)))
        );

        assertEquals(
                List.of(LYRICS, RANKED_COMPLETE),
                service.getRankedTags(
                        url, true, false, List.of(sub(8)))
        );
    }

    @Test
    void rankedCompletenessRequiresAllConditions() {

        var service = service(DATA);

        String url = "https://other.example/";

        for (boolean scored : List.of(true, false)) {

            for (boolean partial : List.of(true, false)) {

                List<String> expected =
                        scored && !partial
                                ? List.of(RANKED_COMPLETE)
                                : List.of();

                assertEquals(
                        expected,
                        service.getRankedTags(
                                url,
                                scored,
                                partial,
                                List.of(sub(8))
                        )
                );
            }
        }
    }

    @Test
    void zeroNegativeOrMissingSubPagesCannotBeComplete() {

        var service = service(DATA);

        String url = "https://other.example/";

        assertTrue(service.getRankedTags(
                url, true, false, List.of(sub(0))
        ).isEmpty());

        assertTrue(service.getRankedTags(
                url, true, false, List.of(sub(-8))
        ).isEmpty());

        assertTrue(service.getRankedTags(
                url, true, false, List.of()
        ).isEmpty());

        assertTrue(service.getRankedTags(
                url, true, false, null
        ).isEmpty());
    }

    @Test
    void anyPositiveSubPageIsEnough() {

        var service = service(DATA);

        assertEquals(
                List.of(RANKED_COMPLETE),
                service.getRankedTags(
                        "https://other.example/",
                        true,
                        false,
                        List.of(sub(-20), sub(0), sub(1))
                )
        );
    }

    @Test
    void fallbackCandidatesKeepDomainTagsOnly() {

        var service = service(DATA);

        assertEquals(
                List.of(LYRICS),
                service.getRankedTags(
                        "https://genius.com/song",
                        false,
                        true,
                        List.of()
                )
        );

        assertEquals(
                List.of(STREAMING),
                service.getRankedTags(
                        "https://open.spotify.com/track/1",
                        false,
                        false,
                        List.of(sub(100))
                )
        );
    }

    @Test
    void partialCandidatesKeepDomainTagsOnly() {

        var service = service(DATA);

        assertEquals(
                List.of(LYRICS),
                service.getRankedTags(
                        "https://genius.com/song",
                        true,
                        true,
                        List.of(sub(8))
                )
        );
    }

    @Test
    void domainMatchingPreservesCaseAndDotBoundaryRules() {

        var service = service(DATA);

        assertEquals(
                List.of(LYRICS),
                service.getRankedTags(
                        "HTTPS://WWW.GENIUS.COM/song",
                        false, true, List.of()
                )
        );

        assertEquals(
                List.of(ENCYCLOPEDIA),
                service.getRankedTags(
                        "https://musicbrainz.org/artist/1",
                        false, true, List.of()
                )
        );

        for (String url : Arrays.asList(
                "https://fakegenius.com/",
                "https://genius.com.evil.example/",
                "https://genius.com@evil.example/",
                "https://apple.com/",
                "ftp://genius.com/",
                "not a url",
                "",
                null)) {

            assertTrue(
                    service.getRankedTags(
                            url, false, true, List.of()
                    ).isEmpty()
            );
        }
    }

    @Test
    void rankedTagsKeepOrderAndMaximumOfThree() {

        var service = service(
                "host,tag\n"
                + "example.com,音樂百科\n"
                + "a.example.com,串流平台\n"
                + "b.a.example.com,歌詞網站\n"
        );

        assertEquals(
                List.of(LYRICS, STREAMING, ENCYCLOPEDIA),
                service.getRankedTags(
                        "https://b.a.example.com/",
                        true,
                        false,
                        List.of(sub(8))
                )
        );
    }

    @Test
    void rankedDomainTagsAreDeduplicated() {

        var service = service(
                "host,tag\n"
                + "example.com,串流平台\n"
                + "a.example.com,串流平台\n"
        );

        assertEquals(
                List.of(STREAMING, RANKED_COMPLETE),
                service.getRankedTags(
                        "https://a.example.com/",
                        true,
                        false,
                        List.of(sub(8))
                )
        );
    }

    @Test
    void missingOrInvalidCsvKeepsCompletenessAvailable() {

        var missing = new TagService(() -> null);

        var invalid = service(
                "wrong,tag\n"
                + "genius.com,歌詞網站\n"
        );

        for (TagService service : List.of(missing, invalid)) {

            assertEquals(
                    List.of(RANKED_COMPLETE),
                    service.getRankedTags(
                            "https://genius.com/",
                            true,
                            false,
                            List.of(sub(1))
                    )
            );

            assertTrue(
                    service.getRankedTags(
                            "https://genius.com/",
                            false,
                            true,
                            List.of()
                    ).isEmpty()
            );
        }
    }

    @Test
    void bothVersionsShareTheSameCachedCsv() {

        AtomicInteger loads = new AtomicInteger();

        var service = new TagService(() -> {

            loads.incrementAndGet();

            return new ByteArrayInputStream(
                    DATA.getBytes(StandardCharsets.UTF_8)
            );
        });

        service.getTags(
                "https://genius.com/",
                true, false, List.of()
        );

        service.getRankedTags(
                "https://spotify.com/",
                true, false, List.of()
        );

        assertEquals(1, loads.get());
    }

    @Test
    void rankedTagListIsImmutable() {

        var service = service(DATA);

        var tags = service.getRankedTags(
                "https://genius.com/",
                true,
                false,
                List.of(sub(8))
        );

        assertThrows(
                UnsupportedOperationException.class,
                () -> tags.add("extra")
        );
    }
}