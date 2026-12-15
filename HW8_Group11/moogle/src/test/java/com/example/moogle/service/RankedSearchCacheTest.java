package com.example.moogle.service;

import com.example.moogle.SearchSettings;
import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.RankedSearchResult;
import com.example.moogle.model.SearchResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RankedSearchCacheTest {

    private static final CrawlBatch SUCCESS = new CrawlBatch(List.of(), false, false);
    private static final List<RankedSearchResult> RESULT = List.of(new RankedSearchResult(
            new SearchResult("Queen", "https://example.com/queen", "", 1, null, null, true, false,
                    List.of("音樂百科"), List.of()),
            "ORIGINAL", null, null, null));

    private final AtomicLong clock = new AtomicLong();
    private final RankedSearchCache cache = new RankedSearchCache(clock::get, new SearchSettings.Cache(100, 600));

    @Test
    void normalizesBothQueriesAndStoresAnImmutableSnapshot() {
        var originalKey = new RankedSearchCache.Key("1.2", "score-a", " ＱＵＥＥＮ　", " ＱＵＥＥＮ\tMusic　 Band ");
        var equivalentKey = key("queen");
        var supplied = new ArrayList<>(RESULT);

        cache.store(originalKey, 200, false, SUCCESS, supplied);
        supplied.clear();

        var cached = cache.get(equivalentKey).orElseThrow();
        assertThat(cached).containsExactlyElementsOf(RESULT);
        assertThatThrownBy(cached::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void fixedTtlStartsAtCompletionAndReadsDoNotExtendIt() {
        var key = key("queen");
        long completedAt = Duration.ofSeconds(40).toNanos();
        clock.set(completedAt);
        cache.store(key, 200, false, SUCCESS, RESULT);

        clock.set(completedAt + Duration.ofSeconds(599).toNanos());
        assertThat(cache.get(key)).contains(RESULT);
        clock.set(completedAt + Duration.ofSeconds(600).toNanos());
        assertThat(cache.get(key)).isEmpty();
    }

    @Test
    void evictsLeastRecentlyReadEntryAtTheCapacityBoundary() {
        for (int i = 0; i < 100; i++) {
            cache.store(key("query " + i), 200, false, SUCCESS, RESULT);
        }
        assertThat(cache.get(key("query 0"))).contains(RESULT);

        cache.store(key("new"), 200, false, SUCCESS, RESULT);

        assertThat(cache.get(key("query 1"))).isEmpty();
        assertThat(cache.get(key("query 0"))).contains(RESULT);
        assertThat(cache.get(key("query 2"))).contains(RESULT);
        assertThat(cache.get(key("new"))).contains(RESULT);
    }

    @Test
    void separatesRankingAndScoringVersionsAndBothQueryParts() {
        cache.store(key("queen"), 200, false, SUCCESS, RESULT);

        assertThat(cache.get(new RankedSearchCache.Key("1.1", "score-a", "queen", "queen music band"))).isEmpty();
        assertThat(cache.get(new RankedSearchCache.Key("1.2", "score-b", "queen", "queen music band"))).isEmpty();
        assertThat(cache.get(new RankedSearchCache.Key("1.2", "score-a", "queen band", "queen music band"))).isEmpty();
        assertThat(cache.get(new RankedSearchCache.Key("1.2", "score-a", "queen", "queen songs"))).isEmpty();
        assertThat(cache.get(key("queen"))).contains(RESULT);
    }

    @Test
    void cachesEmptyAndPartialSuccessButSkipsErrorsCancellationAndBatchLimits() {
        var empty = key("empty");
        var partial = key("partial");
        cache.store(empty, 200, false, SUCCESS, List.of());
        cache.store(partial, 200, false, new CrawlBatch(List.of(new CrawlResult(null, true)), false, false), RESULT);

        assertThat(cache.get(empty)).contains(List.of());
        assertThat(cache.get(partial)).contains(RESULT);

        for (int status : List.of(400, 500, 502, 503, 504)) {
            var failed = key("failure " + status);
            cache.store(failed, status, false, null, List.of());
            assertThat(cache.get(failed)).isEmpty();
        }

        cache.store(key("cancelled"), 200, true, null, List.of());
        cache.store(key("deadline"), 200, false, new CrawlBatch(List.of(), true, false), RESULT);
        cache.store(key("capacity"), 200, false, new CrawlBatch(List.of(), false, true), RESULT);
        cache.store(partial, 200, false, new CrawlBatch(List.of(), true, false), List.of());

        assertThat(cache.get(key("cancelled"))).isEmpty();
        assertThat(cache.get(key("deadline"))).isEmpty();
        assertThat(cache.get(key("capacity"))).isEmpty();
        assertThat(cache.get(partial)).contains(RESULT);
    }

    @Test
    void supportsConcurrentReadsAndWritesWithSharedAndDistinctKeys() throws Exception {
        var executor = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        try {
            var shared = key("shared");
            var tasks = new ArrayList<Callable<Void>>();
            for (int i = 0; i < 8; i++) {
                var distinct = key("worker " + i);
                tasks.add(() -> {
                    start.await();
                    for (int iteration = 0; iteration < 100; iteration++) {
                        cache.store(shared, 200, false, SUCCESS, RESULT);
                        cache.store(distinct, 200, false, SUCCESS, List.of());
                        assertThat(cache.get(shared)).contains(RESULT);
                        assertThat(cache.get(distinct)).contains(List.of());
                    }
                    return null;
                });
            }

            var futures = tasks.stream().map(executor::submit).toList();
            start.countDown();
            for (var future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static RankedSearchCache.Key key(String query) {
        return new RankedSearchCache.Key("1.2", "score-a", query, query + " music band");
    }
}
