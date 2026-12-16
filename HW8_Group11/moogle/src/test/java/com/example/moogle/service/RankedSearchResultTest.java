package com.example.moogle.service;

import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankedSiteScore;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SiteScore;
import com.example.moogle.model.SubPageScore;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.http.MockHttpOutputMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RankedSearchResultTest {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final JacksonJsonHttpMessageConverter converter = new JacksonJsonHttpMessageConverter(mapper);

    @Test
    void assemblesAFlatV12ArrayWithSeparateScoresAndExplicitNulls() throws Exception {
        var child = new SubPageScore("Child", "https://example.com/child", 1, 6);
        var web = RankingV12.web(candidate("web", 1),
                new RankedSiteScore(new SiteScore(10, 13, List.of(child)), 30, true), true, List.of("歌詞網站"));
        var summary = RankingV12.summary(candidate("summary", 2),
                new PageRelevance(null, 0.5, 0, 60, true, true), true, List.of());
        var original = RankingV12.original(candidate("original", 3), false, List.of());
        var ordered = RankingV12.sort(List.of(original, web, summary));

        JsonNode response = encode(RankingV12.toResponse(ordered));

        assertThat(response.isArray()).isTrue();
        assertThat(response.size()).isEqualTo(3);

        JsonNode summaryJson = response.get(0);
        assertThat(summaryJson.get("title").stringValue()).isEqualTo("summary");
        assertThat(summaryJson.get("rankSource").stringValue()).isEqualTo("SUMMARY");
        assertThat(summaryJson.get("rankScore").doubleValue()).isEqualTo(45);
        assertThat(summaryJson.get("fallbackScore").doubleValue()).isEqualTo(45);
        assertThat(summaryJson.get("keywordMatched").booleanValue()).isTrue();
        assertUnscored(summaryJson);

        JsonNode webJson = response.get(1);
        assertThat(webJson.has("candidate")).isFalse();
        assertThat(webJson.get("title").stringValue()).isEqualTo("web");
        assertThat(webJson.get("url").stringValue()).isEqualTo("https://example.com/web");
        assertThat(webJson.get("description").stringValue()).isEqualTo("description");
        assertThat(webJson.get("originalRank").intValue()).isEqualTo(1);
        assertThat(webJson.get("partial").booleanValue()).isTrue();
        assertThat(webJson.get("scored").booleanValue()).isTrue();
        assertThat(webJson.get("tags").get(0).stringValue()).isEqualTo("歌詞網站");
        assertThat(webJson.get("rankSource").stringValue()).isEqualTo("WEB");
        assertThat(webJson.get("rankScore").doubleValue()).isEqualTo(30);
        assertThat(webJson.get("fallbackScore").isNull()).isTrue();
        assertThat(webJson.get("keywordMatched").booleanValue()).isTrue();
        assertThat(webJson.get("pageScore").doubleValue()).isEqualTo(10);
        assertThat(webJson.get("siteScore").doubleValue()).isEqualTo(13);
        assertThat(webJson.get("subPages").get(0).get("pageScore").doubleValue()).isEqualTo(6);

        JsonNode originalJson = response.get(2);
        assertThat(originalJson.get("title").stringValue()).isEqualTo("original");
        assertThat(originalJson.get("rankSource").stringValue()).isEqualTo("ORIGINAL");
        assertThat(originalJson.get("rankScore").isNull()).isTrue();
        assertThat(originalJson.get("fallbackScore").isNull()).isTrue();
        assertThat(originalJson.get("keywordMatched").isNull()).isTrue();
        assertUnscored(originalJson);
    }

    @Test
    void preservesAnEmptyArrayWithoutAnEnvelope() throws Exception {
        JsonNode response = encode(RankingV12.toResponse(List.of()));

        assertThat(response.isArray()).isTrue();
        assertThat(response.size()).isZero();
    }

    private JsonNode encode(Object response) throws Exception {
        var output = new MockHttpOutputMessage();
        converter.write(response, MediaType.APPLICATION_JSON, output);
        return mapper.readTree(output.getBodyAsBytes());
    }

    private static void assertUnscored(JsonNode row) {
        assertThat(row.get("scored").booleanValue()).isFalse();
        assertThat(row.get("pageScore").isNull()).isTrue();
        assertThat(row.get("siteScore").isNull()).isTrue();
        assertThat(row.get("subPages").isArray()).isTrue();
        assertThat(row.get("subPages").size()).isZero();
    }

    private static SearchCandidate candidate(String title, int rank) {
        return new SearchCandidate(title, "https://example.com/" + title, "description", rank);
    }
}
