package com.example.moogle.ai;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import com.example.moogle.ai.AiOverviewModels.*;

/** Independent, bounded, optional summarization. Does not fetch URLs or alter ranking. */
public final class AiOverviewService {
    private static final int MAX_SOURCES = 3;
    private static final int MAX_INPUT_RESULTS = 5;
    private static final int DESCRIPTION_LIMIT = 300;
    private static final Pattern YEAR = Pattern.compile("(?<![0-9])(?:18|19|20)[0-9]{2}(?![0-9])");
    private static final int CACHE_LIMIT = 32;
    private static final long CACHE_TTL = TimeUnit.MINUTES.toNanos(10);
    private static final System.Logger LOG = System.getLogger(AiOverviewService.class.getName());
    private record CacheKey(String query, List<Source> sources) {}
    private record CacheEntry(Overview overview, long created) {}
    private final LinkedHashMap<CacheKey, CacheEntry> cache = new LinkedHashMap<>(16, .75f, true);

    private synchronized Overview cached(CacheKey key) {
        CacheEntry entry = cache.get(key);
        if (entry == null) return null;
        if (System.nanoTime() - entry.created() >= CACHE_TTL) {
            cache.remove(key); return null;
        }
        return entry.overview();
    }

    private synchronized void remember(CacheKey key, Overview overview) {
        cache.put(key, new CacheEntry(overview, System.nanoTime()));
        while (cache.size() > CACHE_LIMIT) cache.remove(cache.keySet().iterator().next());
    }

    private static Overview report(Overview overview, long started, boolean hit) {
        LOG.log(System.Logger.Level.INFO, "ai_overview status=" + overview.status()
                + " cacheHit=" + hit + " elapsedMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        return overview;
    }
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), task -> {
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
        long started = System.nanoTime();
        if (!settings.enabled()) return Overview.empty(Status.DISABLED);
        String cleanQuery = clean(query, 200);
        List<Source> sources = selectSources(rankedResults);
        if (cleanQuery.isBlank() || sources.isEmpty()) return Overview.empty(Status.INSUFFICIENT_DATA);
        CacheKey key = new CacheKey(cleanQuery, sources);
        Overview hit = cached(key);
        if (hit != null) return report(hit, started, true);
        long deadline = started + settings.timeout().toNanos();
        Future<Map<?, ?>> future;
        try {
            future = WORKERS.submit(() -> {
                if (System.nanoTime() - deadline >= 0) throw new TimeoutException();
                return provider.generate(cleanQuery, sources);
            });
        } catch (RejectedExecutionException e) {
            return report(Overview.empty(Status.BUSY), started, false);
        }
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return report(Overview.empty(Status.TIMEOUT), started, false);
            Map<?, ?> raw = future.get(remaining, TimeUnit.NANOSECONDS);
            if (System.nanoTime() - deadline >= 0) return report(Overview.empty(Status.TIMEOUT), started, false);
            Overview overview = validate(raw, sources);
            if (overview.status() == Status.SUCCESS) remember(key, overview);
            return report(overview, started, false);
        } catch (TimeoutException e) {
            return report(Overview.empty(Status.TIMEOUT), started, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return report(Overview.empty(Status.TIMEOUT), started, false);
        } catch (ExecutionException e) {
            return report(Overview.empty(e.getCause() instanceof TimeoutException
                    ? Status.TIMEOUT : Status.UNAVAILABLE), started, false);
        } finally {
            future.cancel(true);
            WORKERS.purge();
        }
    }

    static List<Source> selectSources(List<SearchInput> results) {
        if (results == null) return List.of();
        var sources = new ArrayList<Source>();
        var lowerPriority = new ArrayList<Source>();
        var seen = new HashSet<String>();
        // Inspect only the first five ranked positions; never re-rank or re-search.
        for (int i = 0; i < Math.min(MAX_INPUT_RESULTS, results.size()); i++) {
            SearchInput row = results.get(i);
            if (row == null) continue;
            String url = safeUrl(row.url());
            String title = clean(row.title(), 100);
            String description = evidenceText(row.description());
            if (url == null || title.isBlank() || description.isBlank() || !seen.add(url)) continue;
            // Simple priority heuristic, not a guarantee of factual authority.
            String host = URI.create(url).getHost().toLowerCase(Locale.ROOT);
            String label = title.toLowerCase(Locale.ROOT);
            boolean low = host.equals("douyin.com") || host.endsWith(".douyin.com")
                    || host.equals("tiktok.com") || host.endsWith(".tiktok.com")
                    || label.matches(".*(第.{0,6}次作業|homework|assignment).*" )
                    || label.matches("(?i)^(kugou[0-9]*|酷狗音樂|酷狗音乐|首頁|首页|home)$");
            (low ? lowerPriority : sources).add(new Source(0, title, url, description));
        }
        sources.addAll(lowerPriority);
        var selected = new ArrayList<Source>();
        for (Source source : sources) {
            if (selected.size() == MAX_SOURCES) break;
            selected.add(new Source(selected.size() + 1, source.title(), source.url(), source.description()));
        }
        return List.copyOf(selected);
    }

    // Prefer a complete sentence boundary when it retains enough evidence.
    // Do not translate or invent facts during preprocessing.
    static String evidenceText(String input) {
        String full = clean(input, 2000).replaceAll("\\s+", " ");
        String clipped = clean(full, DESCRIPTION_LIMIT);
        if (clipped.equals(full)) return clipped;
        int end = Math.max(Math.max(clipped.lastIndexOf('。'), clipped.lastIndexOf('！')),
                Math.max(clipped.lastIndexOf('？'), clipped.lastIndexOf(". ")));
        return end >= 150 ? clipped.substring(0, end + 1).strip() : clipped;
    }

    // Narrow lexical safeguard: every explicit year must appear in cited input.
    // This is not semantic fact checking, and cannot verify locations or associations.
    private static boolean yearsSupported(String content, Set<Integer> citations, List<Source> sources) {
        var evidence = new StringBuilder();
        for (Source source : sources) {
            if (citations.contains(source.id())) evidence.append(source.title()).append(' ').append(source.description()).append(' ');
        }
        var allowed = new HashSet<String>();
        YEAR.matcher(evidence).results().forEach(match -> allowed.add(match.group()));
        return YEAR.matcher(content).results().allMatch(match -> allowed.contains(match.group()));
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
                || sections.isEmpty() || sections.size() > 2) return Overview.empty(Status.INVALID_RESPONSE);
        var validated = new ArrayList<Section>();
        var used = new LinkedHashSet<Integer>();
        for (Object entry : sections) {
            if (!(entry instanceof Map<?, ?> section)
                    || !(section.get("heading") instanceof String heading)
                    || !(section.get("items") instanceof List<?> items)
                    || items.isEmpty() || items.size() > 2) return Overview.empty(Status.INVALID_RESPONSE);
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
                if (citations.size() > 2) return Overview.empty(Status.INVALID_RESPONSE);
                if (!yearsSupported(content, citations, sources)) continue;
                used.addAll(citations);
                cleanItems.add(new Item(content, List.copyOf(citations)));
            }
            if (!cleanItems.isEmpty()) validated.add(new Section(heading, cleanItems));
        }
        if (validated.isEmpty()) return Overview.empty(Status.INVALID_RESPONSE);
        return new Overview(Status.SUCCESS, validated,
                sources.stream().filter(s -> used.contains(s.id())).toList());
    }
}
