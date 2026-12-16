package com.example.moogle.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

import static com.example.moogle.service.RelevancePrototype.Policy.CANDIDATE_WITH_NO_QUERY_PENALTY;
import static com.example.moogle.service.RelevancePrototype.Policy.CONTRACT_V12;
import static com.example.moogle.service.ScoringFixtures.page;
import static org.junit.jupiter.api.Assertions.*;

class RankingQualityTest {
    private static final double EPSILON = 1e-9;
    private final RelevancePrototype relevance = new RelevancePrototype();
    private final PageRanker legacy = new PageRanker();

    @Test
    void comparesThreeScoringVersionsAndIsolatesTextScope() {
        var queries = List.of(
                new Query("Bohemian Rhapsody", "Queen", "A Night at the Opera"),
                new Query("Queen", "Queen", "Jazz"),
                new Query("Imagine", "John Lennon", "Imagine"),
                new Query("Yesterday", "The Beatles", "Help!"),
                new Query("Love", "Lana Del Rey", "Lust for Life"),
                new Query("周杰倫", "周杰倫", "范特西"),
                new Query("晴天", "周杰倫", "葉惠美"));
        var results = List.<List<Metrics>>of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (var query : queries) {
            var terms = ScoringFixtures.terms(query.text());
            var candidates = candidates(query);
            var ordered = List.of(
                    order(candidates, c -> legacy.calculateScore(page(c.title(), c.whole()), terms.legacy())),
                    order(candidates, c -> relevance.scorePage(page(c.title(), c.whole()), terms.legacy(),
                            terms.ranking(), CONTRACT_V12).relevanceScore()),
                    order(candidates, c -> relevance.scorePage(page(c.title(), c.whole()), terms.legacy(),
                            terms.ranking(), CANDIDATE_WITH_NO_QUERY_PENALTY).relevanceScore()),
                    order(candidates, c -> relevance.scorePage(page(c.title(), c.main()), terms.legacy(),
                            terms.ranking(), CANDIDATE_WITH_NO_QUERY_PENALTY).relevanceScore()));
            for (int i = 0; i < ordered.size(); i++) {
                var rank = ordered.get(i);
                assertEquals(8, rank.size());
                assertEquals(8, rank.stream().map(Candidate::id).distinct().count());
                var metrics = evaluate(rank.stream().map(Candidate::grade).toList());
                results.get(i).add(metrics);
                System.out.printf(Locale.ROOT, "ADV ranking query=%s policy=%d top=%s grades=%s metrics=%s%n",
                        query.text(), i, rank.stream().limit(5).map(Candidate::id).toList(),
                        rank.stream().map(Candidate::grade).toList(), metrics);
            }
        }
        for (int i = 0; i < results.size(); i++) {
            var rows = results.get(i);
            System.out.printf(Locale.ROOT, "ADV macro policy=%d P3=%.4f P5=%.4f MRR=%.4f NDCG5=%.4f%n",
                    i, mean(rows, Metrics::p3), mean(rows, Metrics::p5), mean(rows, Metrics::rr), mean(rows, Metrics::ndcg5));
        }
    }

    @Test
    void metricDefinitionsHaveIndependentExactExamples() {
        var metrics = evaluate(List.of(0, 3));
        assertEquals(0.5, metrics.p3(), EPSILON);
        assertEquals(0.5, metrics.p5(), EPSILON);
        assertEquals(0.5, metrics.rr(), EPSILON);
        assertEquals(Math.log(2) / Math.log(3), metrics.ndcg5(), EPSILON);
        assertEquals(new Metrics(0, 0, 0, 0), evaluate(List.of()));
        assertEquals(new Metrics(0, 0, 0, 0), evaluate(List.of(0, 0)));
        assertEquals(new Metrics(1, 1, 1, 1), evaluate(List.of(3, 2, 1)));
    }

    @Test
    void tieUsesOriginalRankThenStableIdAndTreatsSignedZeroEqually() {
        var a = new Candidate("a", "", "", "", 0, 2);
        var b = new Candidate("b", "", "", "", 0, 2);
        var c = new Candidate("c", "", "", "", 0, 1);
        assertEquals(List.of(c, a, b), order(List.of(b, a, c), candidate -> candidate == a ? -0.0 : 0.0));
    }

    private static List<Candidate> candidates(Query query) {
        String q = query.text();
        return List.of(
                new Candidate("song", q + " recording notes", q + " song by " + query.artist() + " appears on album "
                        + query.album(), q + " song by " + query.artist() + " appears on album " + query.album(), 3, 5),
                new Candidate("lyrics", q + " lyrics", "Official lyrics and release notes for " + q,
                        "Official lyrics and release notes for " + q, 3, 7),
                new Candidate("artist", query.artist(), query.artist() + " singer and songwriter performed " + q,
                        query.artist() + " singer and songwriter performed " + q, 2, 6),
                new Candidate("album", query.album(), "Album tracklist includes " + q,
                        "Album tracklist includes " + q, 2, 8),
                new Candidate("homonym", q + " lifestyle article", "A reflection unrelated to the recording",
                        "A reflection unrelated to the recording", 0, 3),
                new Candidate("dictionary", q + " dictionary", "dictionary synonym grammar pronunciation " + q,
                        "dictionary synonym grammar pronunciation " + q, 0, 4),
                new Candidate("nav", "Change account settings", (q + " music song album lyrics artist singer band ").repeat(20)
                        + "Change account settings", "Change account settings", 0, 1),
                new Candidate("stuffed", "Trending media", (q + " music song album lyrics ").repeat(100),
                        (q + " music song album lyrics ").repeat(100), 0, 2));
    }

    private static List<Candidate> order(List<Candidate> candidates, ToDoubleFunction<Candidate> scorer) {
        return candidates.stream().map(c -> new Scored(c, scorer.applyAsDouble(c)))
                .sorted(Comparator.comparingDouble((Scored s) -> s.score() == 0 ? 0 : s.score()).reversed()
                        .thenComparingInt(s -> s.candidate().originalRank())
                        .thenComparing(s -> s.candidate().id()))
                .map(Scored::candidate).toList();
    }

    private static Metrics evaluate(List<Integer> ranked) {
        double rr = 0;
        for (int i = 0; i < ranked.size(); i++) {
            if (ranked.get(i) > 0) {
                rr = 1.0 / (i + 1);
                break;
            }
        }
        double ideal = dcg(ranked.stream().sorted(Comparator.reverseOrder()).toList());
        return new Metrics(precision(ranked, 3), precision(ranked, 5), rr, ideal == 0 ? 0 : dcg(ranked) / ideal);
    }

    private static double precision(List<Integer> ranked, int k) {
        int seen = Math.min(k, ranked.size());
        return seen == 0 ? 0 : ranked.stream().limit(seen).filter(grade -> grade > 0).count() / (double) seen;
    }

    private static double dcg(List<Integer> ranked) {
        double score = 0;
        for (int i = 0; i < Math.min(5, ranked.size()); i++) {
            score += Math.expm1(Math.log(2) * ranked.get(i)) * Math.log(2) / Math.log(i + 2);
        }
        return score;
    }

    private static double mean(List<Metrics> rows, ToDoubleFunction<Metrics> metric) {
        return rows.stream().mapToDouble(metric).average().orElseThrow();
    }

    private record Query(String text, String artist, String album) {}

    private record Candidate(String id, String title, String whole, String main, int grade, int originalRank) {}

    private record Scored(Candidate candidate, double score) {}

    private record Metrics(double p3, double p5, double rr, double ndcg5) {}
}
