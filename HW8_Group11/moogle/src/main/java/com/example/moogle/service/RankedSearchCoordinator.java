package com.example.moogle.service;

import com.example.moogle.SearchSettings;
import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.QueryPlan;
import com.example.moogle.model.RankedSearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;

final class RankedSearchCoordinator {
    private static final Logger LOG = LoggerFactory.getLogger(RankedSearchCoordinator.class);

    private final RankedSearchCache cache;
    private final SearchHistoryService history;
    private final LongSupplier nanoTime;
    private final long deadlineNanos;
    private final Map<RankedSearchCache.Key, Work> inFlight = Collections.synchronizedMap(new HashMap<>());

    RankedSearchCoordinator(SearchSettings settings, SearchHistoryService history, LongSupplier nanoTime) {
        this.cache = new RankedSearchCache(nanoTime, settings.cache());
        this.history = Objects.requireNonNull(history, "history");
        this.nanoTime = nanoTime;
        this.deadlineNanos = Duration.ofMillis(settings.deadlineMs()).toNanos();
    }

    /**
     * The leader starts the search once. Its A/B/D adapters must honor the absolute deadline for I/O
     * and can return a partial batch after the deadline, so this coordinator does not time out the response future.
     */
    Subscription submit(QueryPlan plan, String rankingVersion, String scoringVersion,
                        LongFunction<CompletionStage<Outcome>> startWork) {
        var key = new RankedSearchCache.Key(rankingVersion, scoringVersion, plan.originalQuery(), plan.searchQuery());
        var subscriber = new Subscription(plan.originalQuery());
        Work work;
        boolean leader;
        synchronized (inFlight) {
            var cached = cache.get(key);
            if (cached.isPresent()) {
                LOG.atInfo().addKeyValue("requestId", MDC.get("rankedRequestId")).log("ranked_cache_hit");
                subscriber.response.complete(cached.get());
                return subscriber;
            }
            work = inFlight.get(key);
            leader = work == null;
            if (leader) {
                long startedAt = nanoTime.getAsLong();
                work = new Work(UUID.randomUUID(), startedAt, startedAt + deadlineNanos, new CompletableFuture<>());
                inFlight.put(key, work);
            } else {
                LOG.atInfo().addKeyValue("workId", work.id())
                        .addKeyValue("requestId", MDC.get("rankedRequestId")).log("ranked_inflight_join");
            }
        }

        work.response().whenComplete((results, failure) -> {
            if (failure == null) {
                subscriber.response.complete(results);
            } else {
                subscriber.response.completeExceptionally(failure);
            }
        });
        if (leader) {
            LOG.atInfo().addKeyValue("workId", work.id())
                    .addKeyValue("requestId", MDC.get("rankedRequestId")).log("ranked_cache_miss");
            start(key, work, startWork);
        }
        return subscriber;
    }

    private void start(RankedSearchCache.Key key, Work work, LongFunction<CompletionStage<Outcome>> startWork) {
        try (var ignored = MDC.putCloseable("rankedWorkId", work.id().toString())) {
            startWork.apply(work.deadline()).whenComplete((outcome, failure) -> finish(key, work, outcome, failure));
        } catch (RuntimeException | Error failure) {
            finish(key, work, null, failure);
        }
    }

    private void finish(RankedSearchCache.Key key, Work work, Outcome outcome, Throwable failure) {
        synchronized (inFlight) {
            if (inFlight.get(key) != work) {
                return;
            }
            try {
                if (failure == null) {
                    boolean deadline = outcome.crawlBatch().deadlineExceeded()
                            || nanoTime.getAsLong() - work.deadline() >= 0;
                    boolean capacity = outcome.crawlBatch().capacityRejected();
                    if (deadline || capacity) {
                        LOG.atInfo().addKeyValue("workId", work.id())
                                .addKeyValue("deadline", deadline).addKeyValue("capacity", capacity)
                                .log("ranked_cache_skip");
                    } else {
                        cache.store(key, 200, false, outcome.crawlBatch(), outcome.results());
                        LOG.atInfo().addKeyValue("workId", work.id()).log("ranked_cache_store");
                    }
                }
            } catch (RuntimeException cacheFailure) {
                failure = cacheFailure;
            } finally {
                inFlight.remove(key);
            }
        }

        LOG.atInfo().addKeyValue("workId", work.id()).addKeyValue("success", failure == null)
                .addKeyValue("elapsedMs", Duration.ofNanos(nanoTime.getAsLong() - work.startedAt()).toMillis())
                .log("ranked_work_finished");
        if (failure == null) {
            work.response().complete(outcome.results());
        } else {
            work.response().completeExceptionally(failure);
        }
    }

    /** Return this only for successful search work; errors and work cancellation complete the stage exceptionally. */
    record Outcome(List<RankedSearchResult> results, CrawlBatch crawlBatch) {
        Outcome {
            results = List.copyOf(results);
            Objects.requireNonNull(crawlBatch, "crawlBatch");
        }
    }

    private record Work(UUID id, long startedAt, long deadline, CompletableFuture<List<RankedSearchResult>> response) {}

    final class Subscription {
        private final String originalQuery;
        private final CompletableFuture<List<RankedSearchResult>> response = new CompletableFuture<>();
        private final AtomicBoolean finished = new AtomicBoolean();

        private Subscription(String originalQuery) {
            this.originalQuery = originalQuery;
        }

        CompletionStage<List<RankedSearchResult>> response() {
            return response.minimalCompletionStage();
        }

        /** The HTTP adapter calls this after delivery, once per ranked request. */
        void completeHttpRequest(int status) {
            if (response.isDone() && finished.compareAndSet(false, true)
                    && status == 200 && !response.isCompletedExceptionally()) {
                history.record(originalQuery);
            }
        }

        boolean cancel() {
            if (!finished.compareAndSet(false, true)) {
                return false;
            }
            response.cancel(false);
            return true;
        }
    }
}
