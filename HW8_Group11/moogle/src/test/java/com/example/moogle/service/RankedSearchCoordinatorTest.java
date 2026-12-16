package com.example.moogle.service;

import com.example.moogle.SearchSettings;
import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.QueryPlan;
import com.example.moogle.model.RankedSearchResult;
import com.example.moogle.model.SearchResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class RankedSearchCoordinatorTest {

    private static final CrawlBatch SUCCESS = new CrawlBatch(List.of(), false, false);
    private static final List<RankedSearchResult> RESULTS = List.of(new RankedSearchResult(
            new SearchResult("Queen", "https://example.com/queen", "", 1, null, null, true, false,
                    List.of(), List.of()), "ORIGINAL", null, null, null));

    private final AtomicLong clock = new AtomicLong();
    private final SearchHistoryService history = spy(new SearchHistoryService());
    private final RankedSearchCoordinator coordinator = new RankedSearchCoordinator(
            new SearchSettings(30000, new SearchSettings.Crawl(3, 8, 32),
                    new SearchSettings.Cache(100, 600)), history, clock::get);

    @Test
    void sharesOneSearchAndDeadlineButRecordsEachOriginalQueryOnHttpSuccess() {
        long enteredAt = Duration.ofSeconds(5).toNanos();
        long deadline = enteredAt + Duration.ofSeconds(30).toNanos();
        clock.set(enteredAt);
        var work = new CompletableFuture<RankedSearchCoordinator.Outcome>();
        var starts = new AtomicInteger();

        var first = coordinator.submit(new QueryPlan("Queen", "Queen music band"), "1.2", "score-a", expiresAt -> {
            assertThat(expiresAt).isEqualTo(deadline);
            starts.incrementAndGet();
            return work;
        });
        clock.set(enteredAt + Duration.ofSeconds(12).toNanos());
        var second = coordinator.submit(new QueryPlan("ＱＵＥＥＮ", "queen　music band"), "1.2", "score-a", expiresAt -> {
            throw new AssertionError("A joining request must not start a second job");
        });

        work.complete(new RankedSearchCoordinator.Outcome(RESULTS, SUCCESS));
        assertThat(first.response().toCompletableFuture().join()).containsExactlyElementsOf(RESULTS);
        assertThat(second.response().toCompletableFuture().join()).containsExactlyElementsOf(RESULTS);
        assertThat(starts.get()).isEqualTo(1);
        verifyNoInteractions(history);

        first.completeHttpRequest(200);
        first.completeHttpRequest(200);
        second.completeHttpRequest(200);
        verify(history).record("Queen");
        verify(history).record("ＱＵＥＥＮ");
    }

    @Test
    void doesNotShareInFlightWorkAcrossScoringVersions() {
        var oldWork = new CompletableFuture<RankedSearchCoordinator.Outcome>();
        var newWork = new CompletableFuture<RankedSearchCoordinator.Outcome>();
        var first = coordinator.submit(plan("Queen"), "1.2", "score-a", deadline -> oldWork);
        var second = coordinator.submit(plan("Queen"), "1.2", "score-b", deadline -> newWork);

        newWork.complete(new RankedSearchCoordinator.Outcome(List.of(), SUCCESS));
        assertThat(second.response().toCompletableFuture().join()).isEmpty();
        assertThat(first.response().toCompletableFuture()).isNotDone();
        oldWork.complete(new RankedSearchCoordinator.Outcome(RESULTS, SUCCESS));
        assertThat(first.response().toCompletableFuture().join()).containsExactlyElementsOf(RESULTS);
    }

    @Test
    void cachesAnEmptySuccessAndRecordsTheCacheHitAsItsOwnHttpRequest() {
        var first = coordinator.submit(plan("Queen"), "1.2", "score-a",
                deadline -> CompletableFuture.completedFuture(new RankedSearchCoordinator.Outcome(List.of(), SUCCESS)));
        assertThat(first.response().toCompletableFuture().join()).isEmpty();
        first.completeHttpRequest(200);

        var hit = coordinator.submit(plan("Ｑｕｅｅｎ"), "1.2", "score-a", deadline -> {
            throw new AssertionError("An empty cache hit must not start a search");
        });
        assertThat(hit.response().toCompletableFuture().join()).isEmpty();
        hit.completeHttpRequest(200);
        verify(history).record("Queen");
        verify(history).record("Ｑｕｅｅｎ");
    }

    @Test
    void cancellingOneSubscriberDoesNotCancelTheWorkOrCountItsHistory() {
        var work = new CompletableFuture<RankedSearchCoordinator.Outcome>();
        var leaving = coordinator.submit(plan("Queen"), "1.2", "score-a", deadline -> work);
        var continuing = coordinator.submit(plan("queen"), "1.2", "score-a", deadline -> {
            throw new AssertionError("Expected shared work");
        });

        assertThat(leaving.cancel()).isTrue();
        assertThat(work.isCancelled()).isFalse();
        work.complete(new RankedSearchCoordinator.Outcome(RESULTS, SUCCESS));

        assertThat(leaving.response().toCompletableFuture().isCompletedExceptionally()).isTrue();
        leaving.completeHttpRequest(200);
        assertThat(continuing.response().toCompletableFuture().join()).containsExactlyElementsOf(RESULTS);
        continuing.completeHttpRequest(200);
        verify(history).record("queen");
        verify(history, never()).record("Queen");
    }

    @Test
    void failedOrCancelledWorkIsRemovedAndDoesNotCountAsHistory() {
        var work = new CompletableFuture<RankedSearchCoordinator.Outcome>();
        var failed = coordinator.submit(plan("Queen"), "1.2", "score-a", deadline -> work);
        work.completeExceptionally(new IllegalStateException("upstream failure"));
        assertThatThrownBy(() -> failed.response().toCompletableFuture().join())
                .isInstanceOf(CompletionException.class).hasCauseInstanceOf(IllegalStateException.class);
        failed.completeHttpRequest(502);

        var cancelledWork = new CompletableFuture<RankedSearchCoordinator.Outcome>();
        var cancelled = coordinator.submit(plan("Queen"), "1.2", "score-a", deadline -> cancelledWork);
        cancelledWork.cancel(false);
        assertThat(cancelled.response().toCompletableFuture().isCompletedExceptionally()).isTrue();
        cancelled.completeHttpRequest(200);

        var syncFailure = coordinator.submit(plan("Queen"), "1.2", "score-a", deadline -> {
            throw new IllegalArgumentException("search unavailable");
        });
        assertThat(syncFailure.response().toCompletableFuture().isCompletedExceptionally()).isTrue();

        var retry = coordinator.submit(plan("Queen"), "1.2", "score-a",
                deadline -> CompletableFuture.completedFuture(new RankedSearchCoordinator.Outcome(RESULTS, SUCCESS)));
        assertThat(retry.response().toCompletableFuture().join()).containsExactlyElementsOf(RESULTS);
        retry.completeHttpRequest(500);
        verifyNoInteractions(history);
    }

    @Test
    void deliversPartialResultsFromAnExpiredWorkButDoesNotCacheThem() {
        var work = new CompletableFuture<RankedSearchCoordinator.Outcome>();
        var limited = coordinator.submit(plan("Queen"), "1.2", "score-a", deadline -> {
            clock.set(deadline);
            return work;
        });
        work.complete(new RankedSearchCoordinator.Outcome(RESULTS,
                new CrawlBatch(List.of(), true, false)));

        assertThat(limited.response().toCompletableFuture().join()).containsExactlyElementsOf(RESULTS);
        limited.completeHttpRequest(200);
        verify(history).record("Queen");

        var retry = coordinator.submit(plan("queen"), "1.2", "score-a", deadline -> {
            assertThat(deadline).isEqualTo(Duration.ofSeconds(60).toNanos());
            return CompletableFuture.completedFuture(new RankedSearchCoordinator.Outcome(List.of(), SUCCESS));
        });
        assertThat(retry.response().toCompletableFuture().join()).isEmpty();
    }

    @Test
    void concurrentSubscribersElectOnlyOneLeader() throws Exception {
        var work = new CompletableFuture<RankedSearchCoordinator.Outcome>();
        var starts = new AtomicInteger();
        var gate = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(8);
        try {
            var tasks = new ArrayList<Callable<RankedSearchCoordinator.Subscription>>();
            for (int i = 0; i < 8; i++) {
                tasks.add(() -> {
                    gate.await();
                    return coordinator.submit(plan("Queen"), "1.2", "score-a", deadline -> {
                        starts.incrementAndGet();
                        return work;
                    });
                });
            }
            var futures = tasks.stream().map(executor::submit).toList();
            gate.countDown();
            var subscribers = new ArrayList<RankedSearchCoordinator.Subscription>();
            for (var future : futures) {
                subscribers.add(future.get(5, TimeUnit.SECONDS));
            }

            assertThat(starts.get()).isEqualTo(1);
            work.complete(new RankedSearchCoordinator.Outcome(RESULTS, SUCCESS));
            assertThat(subscribers).allSatisfy(subscriber ->
                    assertThat(subscriber.response().toCompletableFuture().join()).containsExactlyElementsOf(RESULTS));
        } finally {
            executor.shutdownNow();
        }
    }

    private static QueryPlan plan(String original) {
        return new QueryPlan(original, original + " music band");
    }
}
