package com.example.moogle;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class KeywordResourceTest {

    @Test
    void readsCanonicalKeywordCsvFromTheClasspath() throws IOException {
        try (var source = KeywordResourceTest.class.getResourceAsStream("/data/music_keywords.csv")) {
            assertNotNull(source, "Keyword CSV must be available on the classpath");
            try (var reader = new BufferedReader(new InputStreamReader(source, StandardCharsets.UTF_8))) {
                String header = reader.readLine();
                assertNotNull(header, "Keyword CSV must contain a header");
                assertEquals("keyword,category,weight", header.replaceFirst("^\uFEFF", ""));
                assertNotNull(reader.readLine(), "Keyword CSV must contain data");
            }
        }
    }
}
