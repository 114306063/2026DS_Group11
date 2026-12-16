package com.example.moogle.service;

import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.Keyword;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.RankedSearchResult;
import com.example.moogle.model.RankingKeywords;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;
import com.example.moogle.service.RelevancePrototype.Policy;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class ScoringPolicyHoldoutTest {
    private final KeywordService keywords = new KeywordService();
    private final RelevancePrototype scorer = new RelevancePrototype();
    private final FallbackScoringPrototype fallback = new FallbackScoringPrototype();
    private final SiteRanker sites = new SiteRanker(new PageRanker());

    @Test
    void comparesThreeExistingPoliciesOnIdenticalIndependentHoldout() throws IOException {
        try (var stream = Objects.requireNonNull(getClass().getResourceAsStream("/scoring-policy-holdout.json"))) {
            var fixtures = JsonMapper.builder().build().readValue(stream, new TypeReference<List<Fixture>>() {});
            assertThat(fixtures).hasSize(10);
            for (var fixture : fixtures) compare(prepare(fixture));
        }
    }

    private void compare(Prepared input) {
        var policies = Policy.values();
        var timings = new EnumMap<Policy, List<Long>>(Policy.class);
        var runs = new EnumMap<Policy, List<RankedSearchResult>>(Policy.class);
        for (var policy : policies) {
            timings.put(policy, new ArrayList<>());
            rank(input, policy);
        }
        for (int round = 0; round < 7; round++) {
            for (int offset = 0; offset < policies.length; offset++) {
                var policy = policies[(round + offset) % policies.length];
                long start = System.nanoTime();
                var result = rank(input, policy);
                timings.get(policy).add(System.nanoTime() - start);
                var previous = runs.putIfAbsent(policy, result);
                if (previous != null) assertThat(result).isEqualTo(previous);
            }
        }

        var baseline = byUrl(runs.get(Policy.CONTRACT_V12));
        for (var policy : policies) {
            var ranked = runs.get(policy);
            assertThat(byUrl(ranked).keySet()).isEqualTo(baseline.keySet());
            assertThat(ranked).allSatisfy(row -> {
                var original = baseline.get(row.candidate().url());
                assertThat(row.candidate()).isEqualTo(original.candidate());
                assertThat(row.rankSource()).isEqualTo(original.rankSource());
                if (row.rankSource().equals("SUMMARY")) {
                    assertThat(row.rankScore()).isEqualTo(row.fallbackScore());
                    assertThat(row.candidate().siteScore()).isNull();
                }
            });
            assertThat(byId(ranked, "zero").rankScore()).isEqualTo(0.0);
            var negative = byId(ranked, "negative");
            if (policy == Policy.CONTRACT_V12) {
                assertThat(negative.rankScore()).isNegative();
                assertThat(negative.keywordMatched()).isTrue();
            } else {
                assertThat(negative.rankScore()).isEqualTo(0.0);
            }
            summarize(input, policy, ranked, timings.get(policy));
        }
    }

    private Prepared prepare(Fixture fixture) {
        var candidates = new ArrayList<SearchCandidate>();
        var crawls = new ArrayList<CrawlResult>();
        var labels = new HashMap<String, Boolean>();
        for (var row : fixture.rows()) {
            String url = "https://" + row.id() + ".example/";
            candidates.add(new SearchCandidate(row.title(), url, row.summary(), candidates.size() + 1));
            crawls.add(new CrawlResult(row.body() == null ? null : tree(row, url), row.partial()));
            labels.put(url, row.relevant());
        }
        var terms = keywords.getRankingKeywords(fixture.query());
        for (var candidate : candidates) {
            assertThat(summary(candidate, terms, Policy.CONTRACT_V12))
                    .isEqualTo(fallback.scoreSummary(candidate.title(), candidate.description(), terms));
        }
        return new Prepared(fixture.query(), List.copyOf(candidates), new CrawlBatch(crawls, false, false), labels,
                keywords.getKeywords(fixture.query()), terms);
    }

    private static WebNode tree(Row row, String url) {
        var children = row.children() == null ? List.<Row>of() : row.children();
        var nodes = IntStream.range(0, children.size())
                .mapToObj(index -> tree(children.get(index), url + (index + 1) + "/")).toList();
        String body = row.id().equals("stuffed") ? (row.body() + " ").repeat(35) : row.body();
        return new WebNode(new WebPage(url, row.title(), body, List.of()), nodes);
    }

    private List<RankedSearchResult> rank(Prepared input, Policy policy) {
        return RankingV12.toResponse(RankingV12.rank(input.candidates(), input.crawls(),
                root -> sites.scoreRankedTree(root,
                        page -> scorer.scorePage(page, input.legacyKeywords(), input.terms(), policy)),
                candidate -> summary(candidate, input.terms(), policy)));
    }

    private Optional<PageRelevance> summary(SearchCandidate candidate, RankingKeywords terms, Policy policy) {
        // Keep production fallback eligibility and let RankingV12 apply the existing discount once.
        var score = scorer.scoreText(candidate.title(), candidate.description(), terms, policy, null);
        return score.queryMatched() ? Optional.of(score) : Optional.empty();
    }

    private static void summarize(Prepared input, Policy policy, List<RankedSearchResult> ranked, List<Long> timings) {
        long top3 = related(input, ranked, 3);
        long top5 = related(input, ranked, 5);
        var first = ranked.get(0).candidate().url();
        var top = ranked.stream().limit(5).map(ScoringPolicyHoldoutTest::id).toList();
        long median = timings.stream().sorted().toList().get(timings.size() / 2);
        System.out.printf(Locale.ROOT, "POLICY_CASE|%s|%s|%d|%d|%b|%d|%d|%d|%s|%s|%s|%d%n",
                input.query(), policy.name(), top3, top5, input.labels().get(first),
                rankOf(ranked, "generic"), rankOf(ranked, "stuffed"), rankOf(ranked, "negative"),
                String.join(",", top), distribution(ranked, "WEB"), distribution(ranked, "SUMMARY"), median);
    }

    private static long related(Prepared input, List<RankedSearchResult> rows, int limit) {
        return rows.stream().limit(limit).filter(row -> input.labels().get(row.candidate().url())).count();
    }

    private static String distribution(List<RankedSearchResult> rows, String source) {
        return rows.stream().filter(row -> row.rankSource().equals(source))
                .map(row -> String.format(Locale.ROOT, "%.8f", row.rankScore()))
                .reduce((left, right) -> left + "," + right).orElse("");
    }

    private static Map<String, RankedSearchResult> byUrl(List<RankedSearchResult> rows) {
        var index = new HashMap<String, RankedSearchResult>();
        rows.forEach(row -> index.put(row.candidate().url(), row));
        return index;
    }

    private static RankedSearchResult byId(List<RankedSearchResult> rows, String expected) {
        return rows.get(rankOf(rows, expected) - 1);
    }

    private static int rankOf(List<RankedSearchResult> rows, String expected) {
        return IntStream.range(0, rows.size()).filter(i -> id(rows.get(i)).equals(expected))
                .findFirst().orElseThrow() + 1;
    }

    private static String id(RankedSearchResult row) {
        return java.net.URI.create(row.candidate().url()).getHost().replace(".example", "");
    }

    private record Fixture(String query, String intent, List<Row> rows) {}
    private record Row(String id, boolean relevant, String title, String body, String summary,
                       List<Row> children, boolean partial) {}
    private record Prepared(String query, List<SearchCandidate> candidates, CrawlBatch crawls,
                            Map<String, Boolean> labels, List<Keyword> legacyKeywords, RankingKeywords terms) {}
}
