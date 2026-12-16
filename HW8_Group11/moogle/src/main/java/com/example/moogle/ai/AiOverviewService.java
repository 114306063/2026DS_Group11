package com.example.moogle.ai;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import com.example.moogle.ai.AiOverviewModels.*;

/** Independent, bounded, optional summarization. Does not fetch URLs or alter ranking. */
public final class AiOverviewService {
    private static final int MAX_SOURCES = 5;
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(
            2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(4), task -> {
                Thread t = new Thread(task, "moogle-ai");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.AbortPolicy());
    private final AiOverviewSettings settings;
    private final AiProvider provider;

    public AiOverviewService(AiOverviewSettings settings, AiProvider provider) {
        this.settings = Objects.requireNonNull(settings);
        this.provider = Objects.requireNonNull(provider);
    }

    public Overview summarize(String query, List<SearchInput> rankedResults) {
        if (!settings.enabled()) return Overview.empty(Status.DISABLED);
        String cleanQuery = clean(query, 200);
        List<Source> sources = selectSources(rankedResults);
        if (cleanQuery.isBlank() || sources.isEmpty()) return Overview.empty(Status.INSUFFICIENT_DATA);
        long deadline = System.nanoTime() + settings.timeout().toNanos();
        Future<Map<?, ?>> future;
        try {
            future = WORKERS.submit(() -> {
                if (System.nanoTime() - deadline >= 0) throw new TimeoutException();
                return provider.generate(cleanQuery, sources);
            });
        } catch (RejectedExecutionException e) {
            return Overview.empty(Status.BUSY);
        }
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return Overview.empty(Status.TIMEOUT);
            Map<?, ?> raw = future.get(remaining, TimeUnit.NANOSECONDS);
            if (System.nanoTime() - deadline >= 0) return Overview.empty(Status.TIMEOUT);
            return validate(raw, sources);
        } catch (TimeoutException e) {
            return Overview.empty(Status.TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Overview.empty(Status.TIMEOUT);
        } catch (ExecutionException e) {
            return Overview.empty(e.getCause() instanceof TimeoutException
                    ? Status.TIMEOUT : Status.UNAVAILABLE);
        } finally {
            future.cancel(true);
            WORKERS.purge();
        }
    }

    static List<Source> selectSources(List<SearchInput> results) {
        if (results == null) return List.of();
        var sources = new ArrayList<Source>();
        var seen = new HashSet<String>();
        // Inspect only the first five ranked positions; never re-rank or re-search.
        for (int i = 0; i < Math.min(MAX_SOURCES, results.size()); i++) {
            SearchInput row = results.get(i);
            if (row == null) continue;
            String url = safeUrl(row.url());
            String title = clean(row.title(), 200);
            String description = clean(row.description(), 1000);
            if (url == null || title.isBlank() || description.isBlank() || !seen.add(url)) continue;
            sources.add(new Source(sources.size() + 1, title, url, description));
        }
        return List.copyOf(sources);
    }

    private static String safeUrl(String input) {
        if (input == null || input.length() > 2048) return null;
        try {
            URI uri = URI.create(input);
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))
                    || uri.getHost() == null || uri.getUserInfo() != null) return null;
            // URL is only a citation, never fetched by this module.
            return uri.toASCIIString();
        } catch (IllegalArgumentException e) { return null; }
    }

    static String clean(String input, int limit) {
        if (input == null) return "";
        String value = input.replaceAll("[\\p{Cc}\\p{Cf}]", " ").strip();
        int size = value.codePointCount(0, value.length());
        return size > limit ? value.substring(0, value.offsetByCodePoints(0, limit)) : value;
    }

    static Overview validate(Map<?, ?> raw, List<Source> sources) {
        if (raw == null || !(raw.get("sections") instanceof List<?> sections)
                || sections.isEmpty() || sections.size() > 4) return Overview.empty(Status.INVALID_RESPONSE);
        var validated = new ArrayList<Section>();
        var used = new LinkedHashSet<Integer>();
        for (Object entry : sections) {
            if (!(entry instanceof Map<?, ?> section)
                    || !(section.get("heading") instanceof String heading)
                    || !(section.get("items") instanceof List<?> items)
                    || items.isEmpty() || items.size() > 4) return Overview.empty(Status.INVALID_RESPONSE);
            heading = clean(heading, 100);
            if (heading.isBlank()) return Overview.empty(Status.INVALID_RESPONSE);
            var cleanItems = new ArrayList<Item>();
            for (Object entryItem : items) {
                if (!(entryItem instanceof Map<?, ?> item)
                        || !(item.get("text") instanceof String content)
                        || !(item.get("sourceIds") instanceof List<?> ids)
                        || ids.isEmpty() || ids.size() > MAX_SOURCES) return Overview.empty(Status.INVALID_RESPONSE);
                content = clean(content, 500);
                if (content.isBlank()) return Overview.empty(Status.INVALID_RESPONSE);
                var citations = new LinkedHashSet<Integer>();
                for (Object id : ids) {
                    if (!(id instanceof Number number)) return Overview.empty(Status.INVALID_RESPONSE);
                    double value = number.doubleValue();
                    if (!Double.isFinite(value) || value != Math.rint(value) || value < 1
                            || value > sources.size()) return Overview.empty(Status.INVALID_RESPONSE);
                    citations.add((int) value);
                }
                used.addAll(citations);
                cleanItems.add(new Item(content, List.copyOf(citations)));
            }
            validated.add(new Section(heading, cleanItems));
        }
        return new Overview(Status.SUCCESS, validated,
                sources.stream().filter(s -> used.contains(s.id())).toList());
    }
}
