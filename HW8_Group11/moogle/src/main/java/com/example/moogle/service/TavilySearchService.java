package com.example.moogle.service;

import com.example.moogle.model.SearchCandidate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.*;

import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

@Service
public class TavilySearchService {

    private static final ThreadPoolExecutor SEARCH_POOL =
            new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(32), task -> {
                        Thread thread = new Thread(task, "moogle-tavily");
                        thread.setDaemon(true);
                        return thread;
                    }, new ThreadPoolExecutor.AbortPolicy());

    private final boolean enabled;
    private final String apiKey;
    private final RestTemplate client;
    private final LongSupplier clock;

    @Autowired
    public TavilySearchService(
            @Value("${tavily.enabled:false}") boolean enabled,
            @Value("${tavily.apiKey:}") String apiKey) {

        this(enabled, apiKey, clientWithTimeouts());
    }

    TavilySearchService(
            boolean enabled,
            String apiKey,
            RestTemplate client) {

        this(enabled, apiKey, client, System::nanoTime);
    }

    TavilySearchService(
            boolean enabled,
            String apiKey,
            RestTemplate client,
            LongSupplier clock) {

        this.enabled = enabled;
        this.apiKey = apiKey;
        this.client = client;
        this.clock = clock;
    }

    private static RestTemplate clientWithTimeouts() {

        var factory = new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);

        return new RestTemplate(factory);
    }

    static class SearchFailure extends RuntimeException {

        final HttpStatus status;

        SearchFailure(HttpStatus status) {
            super(status.getReasonPhrase());
            this.status = status;
        }
    }

    private void ensureAvailable() {

        if (!enabled || apiKey.isBlank()) {
            throw new SearchFailure(
                    HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private void ensureRemaining(long deadlineNanos) {

        if (clock.getAsLong() - deadlineNanos >= 0) {
            throw new SearchFailure(
                    HttpStatus.GATEWAY_TIMEOUT
            );
        }
    }

    // Existing v1.1 upstream behavior.
    private List<?> results(String query) {

        ensureAvailable();

        return requestResults(query, client);
    }

    private List<?> requestResults(
            String query, RestTemplate transport) {

        var headers = new HttpHeaders();

        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);

        var request = new HttpEntity<>(
                Map.of(
                        "query", query,
                        "max_results", 10
                ),
                headers
        );

        try {

            Map<?, ?> body = transport.postForObject(
                    "https://api.tavily.com/search",
                    request,
                    Map.class
            );

            if (body != null
                    && body.get("results") instanceof List<?> items) {

                return items;
            }

        } catch (RestClientResponseException e) {

            if (e.getStatusCode().value() == 504
                    || e.getStatusCode().value() == 408) {

                throw new SearchFailure(
                        HttpStatus.GATEWAY_TIMEOUT
                );
            }

        } catch (RestClientException e) {

            if (e.getMostSpecificCause()
                    instanceof SocketTimeoutException) {

                throw new SearchFailure(
                        HttpStatus.GATEWAY_TIMEOUT
                );
            }
        }

        throw new SearchFailure(HttpStatus.BAD_GATEWAY);
    }

    // Preserve the original candidate search method.
    public List<SearchCandidate> searchCandidates(
            String query) {

        return parseCandidates(results(query));
    }

    // v1.2 entry point.
    // Receives the search string already prepared by KeywordService.
    public List<SearchCandidate> searchCandidates(
            String searchQuery,
            long deadlineNanos) {

        ensureAvailable();
        ensureRemaining(deadlineNanos);
        Future<List<SearchCandidate>> future;
        try {
            future = SEARCH_POOL.submit(() -> searchWithinDeadline(searchQuery, deadlineNanos));
        } catch (RejectedExecutionException e) {
            throw new SearchFailure(HttpStatus.SERVICE_UNAVAILABLE);
        }
        try {
            long remaining = deadlineNanos - clock.getAsLong();
            if (remaining <= 0) throw new SearchFailure(HttpStatus.GATEWAY_TIMEOUT);
            List<SearchCandidate> candidates = future.get(remaining, TimeUnit.NANOSECONDS);
            ensureRemaining(deadlineNanos);
            return candidates;
        } catch (TimeoutException e) {
            throw new SearchFailure(HttpStatus.GATEWAY_TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SearchFailure(HttpStatus.GATEWAY_TIMEOUT);
        } catch (ExecutionException e) {
            ensureRemaining(deadlineNanos);
            if (e.getCause() instanceof SearchFailure failure) throw failure;
            throw new SearchFailure(HttpStatus.BAD_GATEWAY);
        } finally {
            future.cancel(true);
            SEARCH_POOL.purge();
        }
    }

    private List<SearchCandidate> searchWithinDeadline(String searchQuery, long deadlineNanos) {
        ensureRemaining(deadlineNanos);
        RestTemplate transport = client;

        // Create a request-local transport when using the production
        // HTTP factory. Never mutate shared client timeout settings.
        if (client.getRequestFactory()
                instanceof SimpleClientHttpRequestFactory) {

            long remainingNanos =
                    deadlineNanos - clock.getAsLong();

            if (remainingNanos <= 0) {
                throw new SearchFailure(
                        HttpStatus.GATEWAY_TIMEOUT
                );
            }

            long remainingMillis = Math.max(
                    1,
                    TimeUnit.NANOSECONDS.toMillis(
                            remainingNanos
                    )
            );

            var factory = new SimpleClientHttpRequestFactory();

            factory.setConnectTimeout(
                    (int) Math.min(3000, remainingMillis)
            );

            factory.setReadTimeout(
                    (int) Math.min(5000, remainingMillis)
            );

            transport = new RestTemplate(factory);
        }

        ensureRemaining(deadlineNanos);

        List<?> raw;

        try {

            // Exactly one upstream request.
            raw = requestResults(searchQuery, transport);

        } catch (SearchFailure failure) {

            ensureRemaining(deadlineNanos);

            throw failure;
        }

        ensureRemaining(deadlineNanos);

        List<SearchCandidate> candidates =
                parseCandidates(raw);

        ensureRemaining(deadlineNanos);

        return candidates;
    }

    private List<SearchCandidate> parseCandidates(
            List<?> raw) {

        var candidates =
                new ArrayList<SearchCandidate>();

        var seen = new HashSet<String>();

        for (int i = 0;
                i < Math.min(10, raw.size());
                i++) {

            if (!(raw.get(i) instanceof Map<?, ?> row)
                    || !(row.get("url") instanceof String url)) {

                continue;
            }

            var canonical = CrawlUrls.canonical(url);

            if (canonical != null
                    && seen.add(canonical.toASCIIString())) {

                candidates.add(
                        new SearchCandidate(
                                string(row.get("title")),
                                url,
                                string(row.get("content")),
                                i + 1
                        )
                );
            }
        }

        return List.copyOf(candidates);
    }

    private static String string(Object value) {

        return value instanceof String text
                ? text : "";
    }

    // Preserve the original legacy search endpoint behavior.
    public Map<String, String> search(String query) {

        var legacy =
                new LinkedHashMap<String, String>();

        try {

            for (Object item : results(query)) {

                if (item instanceof Map<?, ?> row
                        && !string(row.get("title")).isEmpty()
                        && !string(row.get("url")).isEmpty()) {

                    legacy.put(
                            string(row.get("title")),
                            string(row.get("url"))
                    );
                }
            }

        } catch (SearchFailure ignored) {

            // The original endpoint represents
            // upstream errors as an empty map.
        }

        return legacy;
    }
}
