package com.example.moogle.service;

import com.example.moogle.SearchSettings;
import com.example.moogle.model.CrawlBatch;
import com.example.moogle.model.CrawlResult;
import com.example.moogle.model.Keyword;
import com.example.moogle.model.PageRelevance;
import com.example.moogle.model.QueryPlan;
import com.example.moogle.model.RankedSearchResult;
import com.example.moogle.model.SearchCandidate;
import com.example.moogle.model.SearchResult;
import com.example.moogle.model.SiteScore;
import com.example.moogle.model.WebNode;
import com.example.moogle.model.WebPage;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;

public class Ranker {

    private static final Logger LOG = LoggerFactory.getLogger(Ranker.class);
    // Increment the revision when the contract scoring semantics change.
    private static final String SCORING_VERSION = RelevancePrototype.Policy.CONTRACT_V12.name()
            + "-r1-summary-" + RankingV12.SUMMARY_DISCOUNT;

    private static final Comparator<SearchResult> RESULT_ORDER = Comparator
            .comparing(SearchResult::scored).reversed()
            .thenComparing(Comparator.comparingDouble(Ranker::sortableScore).reversed())
            .thenComparingInt(SearchResult::originalRank)
            .thenComparing(SearchResult::url);

    private final TavilySearchService search;
    private final KeywordService keywords;
    private final WebCrawler crawler;
    private final SiteRanker siteRanker;
    private final TagService tagService;
    private final RankedSearchCoordinator coordinator;
    private final RelevancePrototype relevance = new RelevancePrototype();
    private final FallbackScoringPrototype fallback = new FallbackScoringPrototype();

    public Ranker(TavilySearchService search, KeywordService keywords, WebCrawler crawler,
                  SiteRanker siteRanker, TagService tagService, SearchSettings settings, SearchHistoryService history) {
        this.search = search;
        this.keywords = keywords;
        this.crawler = crawler;
        this.siteRanker = siteRanker;
        this.tagService = tagService;
        this.coordinator = new RankedSearchCoordinator(settings, history, System::nanoTime);
    }

    public List<SearchResult> rank(String query) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        List<SearchCandidate> candidates;
        try {
            candidates = search.searchCandidates(query);
        } catch (RuntimeException exception) {
            throw new UpstreamFailure(exception);
        }
        if (candidates.isEmpty()) {
            return List.of();
        }

        List<Keyword> queryKeywords = keywords.getKeywords(query);
        return candidates.stream()
                .map(candidate -> score(candidate, queryKeywords, deadline))
                .sorted(RESULT_ORDER)
                .toList();
    }

    public List<RankedSearchResult> rankV12(String originalQuery, Consumer<IntConsumer> registerCompletion) {
        QueryPlan plan = timed("query_plan", () -> keywords.planQuery(originalQuery));
        var subscription = coordinator.submit(plan, "1.2", SCORING_VERSION,
                deadline -> CompletableFuture.completedFuture(rankV12(plan, deadline)));
        try {
            var results = subscription.response().toCompletableFuture().get();
            registerCompletion.accept(subscription::completeHttpRequest);
            return results;
        } catch (InterruptedException failure) {
            subscription.cancel();
            Thread.currentThread().interrupt();
            throw new UpstreamFailure(failure);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            if (failure.getCause() instanceof Error cause) {
                throw cause;
            }
            throw new IllegalStateException("Ranked search failed", failure.getCause());
        }
    }

    public List<RankedSearchResult> rankV12(String originalQuery, long deadlineNanos) {
        return rankV12(keywords.planQuery(originalQuery), deadlineNanos).results();
    }

    private RankedSearchCoordinator.Outcome rankV12(QueryPlan plan, long deadlineNanos) {
        var rankingKeywords = timed("ranking_keywords", () -> keywords.getRankingKeywords(plan.originalQuery()));
        var legacyKeywords = timed("legacy_keywords", () -> keywords.getKeywords(plan.originalQuery()));
        return rankV12(plan, deadlineNanos,
                page -> relevance.scorePage(page, legacyKeywords, rankingKeywords,
                        RelevancePrototype.Policy.CONTRACT_V12),
                candidate -> fallback.scoreSummary(candidate.title(), candidate.description(), rankingKeywords));
    }

    RankedSearchCoordinator.Outcome rankV12(
            QueryPlan plan, long deadlineNanos, Function<WebPage, PageRelevance> scorePage,
            Function<SearchCandidate, Optional<PageRelevance>> scoreSummary) {
        List<SearchCandidate> candidates;
        try {
            LOG.atInfo().addKeyValue("workId", MDC.get("rankedWorkId")).log("ranked_tavily_call");
            candidates = timed("tavily", () -> search.searchCandidates(plan.searchQuery(), deadlineNanos));
        } catch (RuntimeException exception) {
            throw new UpstreamFailure(exception);
        }
        if (candidates.isEmpty()) {
            return new RankedSearchCoordinator.Outcome(List.of(), new CrawlBatch(List.of(), false, false));
        }

        CrawlBatch batch = timed("crawl", () -> crawler.crawlCandidates(candidates, deadlineNanos));
        var results = RankingV12.rankWithSiteServices(candidates, batch, siteRanker, tagService,
                scorePage, scoreSummary);
        return new RankedSearchCoordinator.Outcome(results, batch);
    }

    private static <T> T timed(String stage, Supplier<T> operation) {
        long started = System.nanoTime();
        try {
            return operation.get();
        } finally {
            logStage(stage, System.nanoTime() - started);
        }
    }

    static void logStage(String stage, long elapsedNanos) {
        LOG.atInfo().addKeyValue("stage", stage).addKeyValue("workId", MDC.get("rankedWorkId"))
                .addKeyValue("requestId", MDC.get("rankedRequestId"))
                .addKeyValue("elapsedMicros", TimeUnit.NANOSECONDS.toMicros(elapsedNanos)).log("ranked_stage");
    }

    private SearchResult score(SearchCandidate candidate, List<Keyword> queryKeywords, long deadline) {
        CrawlResult crawl;
        try {
            crawl = crawler.crawl(candidate.url(), deadline);
        } catch (RuntimeException failure) {
            return unscored(candidate, true);
        }
        WebNode root = crawl.root();
        if (root == null) {
            return unscored(candidate, true);
        }

        SiteScore score;
        try {
            score = siteRanker.scoreTree(root, queryKeywords);
        } catch (RuntimeException failure) {
            return unscored(candidate, crawl.partial());
        }

        var tags = tagService.getTags(candidate.url(), true, crawl.partial(), score.subPages());
        return new SearchResult(candidate.title(), candidate.url(), candidate.description(), candidate.originalRank(),
                score.rootPageScore(), score.siteScore(), crawl.partial(), true, tags, score.subPages());
    }

    private SearchResult unscored(SearchCandidate candidate, boolean partial) {
        var tags = tagService.getTags(candidate.url(), false, partial, List.of());
        return new SearchResult(candidate.title(), candidate.url(), candidate.description(),
                candidate.originalRank(), null, null, partial, false, tags, List.of());
    }

    private static double sortableScore(SearchResult result) {
        return result.scored() && result.siteScore() != 0 ? result.siteScore() : 0;
    }

    public static final class UpstreamFailure extends RuntimeException {
        public UpstreamFailure(Throwable cause) {
            super(cause);
        }

        public HttpStatus status() {
            return getCause() instanceof TavilySearchService.SearchFailure failure
                    ? failure.status : HttpStatus.BAD_GATEWAY;
        }
    }
}
