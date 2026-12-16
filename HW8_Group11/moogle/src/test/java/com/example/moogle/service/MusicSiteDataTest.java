package com.example.moogle.service;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MusicSiteDataTest {

    private static final Map<String, String> NEW_SITES =
            Map.ofEntries(
                    Map.entry("uta-net.com", "歌詞網站"),
                    Map.entry("utaten.com", "歌詞網站"),
                    Map.entry("j-lyric.net", "歌詞網站"),
                    Map.entry("deezer.com", "串流平台"),
                    Map.entry("tidal.com", "串流平台"),
                    Map.entry("bandcamp.com", "串流平台"),
                    Map.entry("streetvoice.com", "串流平台"),
                    Map.entry("music.amazon.com", "串流平台"),
                    Map.entry("music.line.me", "串流平台"),
                    Map.entry("discogs.com", "音樂百科"),
                    Map.entry("setlist.fm", "音樂百科")
            );

    @Test
    void validatesPackagedMusicSiteCsv() throws Exception {

        InputStream stream = getClass()
                .getResourceAsStream("/data/music_sites.csv");

        assertNotNull(stream, "Missing music_sites.csv");

        Set<String> hosts = new HashSet<>();

        Set<String> allowedTags = Set.of(
                "歌詞網站", "串流平台", "音樂百科");

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        stream,
                        StandardCharsets.UTF_8.newDecoder()))) {

            assertEquals("host,tag", reader.readLine());

            String line;

            while ((line = reader.readLine()) != null) {

                if (line.isBlank()) {
                    continue;
                }

                String[] columns = line.split(",", -1);

                assertEquals(2, columns.length, line);

                String host = columns[0];
                String tag = columns[1];

                assertTrue(
                        host.matches("[a-z0-9-]+(\\.[a-z0-9-]+)+"),
                        "Invalid host: " + host);

                assertTrue(
                        allowedTags.contains(tag),
                        "Invalid tag: " + tag);

                assertTrue(
                        hosts.add(host),
                        "Duplicate host: " + host);

                if (NEW_SITES.containsKey(host)) {
                    assertEquals(NEW_SITES.get(host), tag);
                }
            }
        }

        assertTrue(hosts.size() >= 22);

        assertTrue(hosts.containsAll(NEW_SITES.keySet()));

        assertTrue(hosts.containsAll(List.of(
                "genius.com",
                "musixmatch.com",
                "azlyrics.com",
                "mojim.com",
                "spotify.com",
                "music.apple.com",
                "music.youtube.com",
                "kkbox.com",
                "soundcloud.com",
                "musicbrainz.org",
                "allmusic.com"
        )));
    }

    @Test
    void classifiesEveryNewDomain() {

        TagService subject = new TagService();

        NEW_SITES.forEach((host, tag) -> {

            assertEquals(
                    List.of(tag),
                    subject.getRankedTags(
                            "https://" + host + "/",
                            false, true, List.of()),
                    host
            );
        });
    }

    @Test
    void recognizesValidSubdomains() {

        TagService subject = new TagService();

        assertEquals(
                List.of("串流平台"),
                subject.getRankedTags(
                        "https://artist.bandcamp.com/album/demo",
                        false, true, List.of())
        );

        assertEquals(
                List.of("歌詞網站"),
                subject.getRankedTags(
                        "https://www.uta-net.com/song/123/",
                        false, true, List.of())
        );
    }

    @Test
    void rejectsLookalikeDomains() {

        TagService subject = new TagService();

        for (String url : List.of(
                "https://fakebandcamp.com/",
                "https://bandcamp.com.example.org/",
                "https://notdiscogs.com/",
                "https://discogs.com.example.org/",
                "https://music.amazon.com.example.org/")) {

            assertTrue(
                    subject.getRankedTags(
                            url, false, true, List.of())
                            .isEmpty(),
                    url
            );
        }
    }

    @Test
    void avoidsTaggingGeneralPurposeDomains() {

        TagService subject = new TagService();

        for (String url : List.of(
                "https://www.amazon.com/",
                "https://www.apple.com/",
                "https://www.youtube.com/",
                "https://en.wikipedia.org/")) {

            assertTrue(
                    subject.getRankedTags(
                            url, false, true, List.of())
                            .isEmpty(),
                    url
            );
        }
    }
}