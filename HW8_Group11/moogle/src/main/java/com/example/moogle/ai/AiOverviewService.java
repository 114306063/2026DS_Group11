package com.example.moogle.ai;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import com.example.moogle.ai.AiOverviewModels.*;

/** Independent, bounded, optional summarization. Does not fetch URLs or alter ranking. */
public final class AiOverviewService {
    private static final int MAX_SOURCES = 3;
    static final int MAX_INPUT_RESULTS = 10;
    private static final int MIN_PREFERRED_SOURCES = 2;
    private static final Set<String> LOWER_PRIORITY_DOMAINS = Set.of(
            "facebook.com", "instagram.com", "threads.net", "threads.com", "twitter.com", "x.com",
            "reddit.com", "youtube.com", "youtu.be", "scribd.com", "prezi.com", "slideshare.net", "fandom.com");
    private static final int DESCRIPTION_LIMIT = 360;
    private static final Pattern YEAR = Pattern.compile("(?<![0-9])(?:18|19|20)[0-9]{2}(?![0-9])");
    private static final int CACHE_LIMIT = 32;
    private static final long CACHE_TTL = TimeUnit.MINUTES.toNanos(10);
    private static final System.Logger LOG = System.getLogger(AiOverviewService.class.getName());
    private record CacheKey(String query, String version, List<Source> sources) {}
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
        return summarize(query, "1.1", rankedResults);
    }

    Overview summarize(String query, String version, List<SearchInput> rankedResults) {
        long started = System.nanoTime();
        if (!settings.enabled()) return Overview.empty(Status.DISABLED);
        String cleanQuery = clean(query, 200);
        List<Source> sources = selectSources(rankedResults);
        if (cleanQuery.isBlank() || sources.isEmpty()) return Overview.empty(Status.INSUFFICIENT_DATA);
        CacheKey key = new CacheKey(query, version, sources);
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

    private record Candidate(String title, String url, String description, String hostKey,
                             boolean lowerPriority) {}

    static List<Source> selectSources(List<SearchInput> results) {
        if (results == null) return List.of();
        var preferred = new ArrayList<Candidate>();
        var fallback = new ArrayList<Candidate>();
        // Inspect only the bounded server-provided ranked window; preserve order within each tier.
        // Platform type is a heuristic, not a guarantee of editorial authority or factual accuracy.
        for (int i = 0; i < Math.min(MAX_INPUT_RESULTS, results.size()); i++) {
            SearchInput row = results.get(i);
            if (row == null) continue;
            String url = safeUrl(row.url());
            String title = clean(row.title(), 100);
            String description = evidenceText(row.description());
            if (url == null || title.isBlank() || description.isBlank()) continue;
            String host = URI.create(url).getHost().toLowerCase(Locale.ROOT);
            if (lowQuality(host, title.toLowerCase(Locale.ROOT))) continue;
            String hostKey = host.replaceFirst("^www\\.", "");
            if (hostMatches(host, "wikipedia.org")) hostKey = "wikipedia.org";
            // Different subdomains of the same known sharing platform are not independent sources.
            for (String domain : LOWER_PRIORITY_DOMAINS) {
                if (hostMatches(host, domain)) { hostKey = domain; break; }
            }
            boolean lower = LOWER_PRIORITY_DOMAINS.contains(hostKey);
            Candidate candidate = new Candidate(title, url, description, hostKey, lower);
            (lower ? fallback : preferred).add(candidate);
        }
        var selected = new ArrayList<Source>();
        var seenUrls = new HashSet<String>();
        var seenHosts = new HashSet<String>();
        var seenEvidence = new HashSet<String>();
        preferred.addAll(fallback);
        for (Candidate candidate : preferred) {
            // Do not fill an otherwise useful summary with sharing-platform evidence just to reach 3.
            if (selected.size() == MAX_SOURCES
                    || (candidate.lowerPriority() && selected.size() >= MIN_PREFERRED_SOURCES)) break;
            String urlKey = candidate.url().split("#", 2)[0];
            String evidenceKey = fingerprint(candidate.description());
            if (evidenceKey.isEmpty() || seenUrls.contains(urlKey) || seenHosts.contains(candidate.hostKey())
                    || seenEvidence.contains(evidenceKey)) continue;
            seenUrls.add(urlKey);
            seenHosts.add(candidate.hostKey());
            seenEvidence.add(evidenceKey);
            selected.add(new Source(selected.size() + 1, candidate.title(), candidate.url(), candidate.description()));
        }
        return List.copyOf(selected);
    }

    private static boolean hostMatches(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    private static boolean lowQuality(String host, String title) {
        return host.equals("douyin.com") || host.endsWith(".douyin.com")
                || host.equals("tiktok.com") || host.endsWith(".tiktok.com")
                || title.matches(".*(第.{0,8}次作[業业]|[课課]堂[練练][習习]|[课課]程作[業业]|(?:homework|assignment)\\s*#?\\d+).*")
                || title.matches("^(作[業业]|課堂作業|课程作业)$")
                || title.matches("(?i)^(kugou[0-9]*|酷狗音樂|酷狗音乐|首頁|首页|home)$");
    }

    private static String fingerprint(String text) {
        return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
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

    // Narrow display-only normalization, not a full Simplified/Traditional converter.
    // Avoid global conversion of ambiguous characters such as 后, 干, 台 and 发.
    static String traditional(String text) {
        String value = text;
        String[][] phrases = {{"发行", "發行"}, {"发布", "發布"}, {"发表", "發表"},
                {"发展", "發展"}, {"发现", "發現"}, {"发售", "發售"}, {"发起", "發起"}, {"发声", "發聲"}, {"出道后", "出道後"},
                {"之后", "之後"}, {"后来", "後來"}, {"专辑", "專輯"},
                {"音乐", "音樂"}, {"作词", "作詞"}, {"制作人", "製作人"},
                {"制作", "製作"}, {"台湾", "臺灣"}, {"信息", "資訊"}};
        for (String[] pair : phrases) value = value.replace(pair[0], pair[1]);
        String simplified = "乐词艺专辑录创奖获荣誉国湾东门风华语说写读听见观众经纪团员实剧演";
        String traditional = "樂詞藝專輯錄創獎獲榮譽國灣東門風華語說寫讀聽見觀眾經紀團員實劇演";
        // '发' is ambiguous (發/髮); only phrase rules above convert it.
        var out = new StringBuilder(value.length());
        for (char ch : value.toCharArray()) {
            int index = simplified.indexOf(ch);
            out.append(index < 0 ? ch : traditional.charAt(index));
        }
        return out.toString().replace("职业", "職業").replace("职", "職")
                .replace("业", "業").replace("张", "張").replace("导", "導")
                .replace("编", "編").replace("为", "為").replace("出生于", "出生於")
                .replace("發行于", "發行於").replace("成立于", "成立於")
                .replace("位于", "位於").replace("發布于", "發布於")
                .replace("这", "這").replace("个", "個").replace("与", "與")
                .replace("时", "時").replace("间", "間").replace("让", "讓")
                .replace("还", "還").replace("对", "對").replace("从", "從")
                .replace("学", "學").replace("习", "習").replace("体", "體")
                .replace("类", "類").replace("节", "節").replace("较", "較")
                .replace("认", "認").replace("识", "識").replace("历", "歷")
                .replace("传", "傳").replace("统", "統").replace("成为", "成為");
    }

    private static boolean chineseProse(String text) {
        long han = text.codePoints().filter(cp -> Character.UnicodeScript.of(cp)
                == Character.UnicodeScript.HAN).count();
        long letters = text.codePoints().filter(Character::isLetter).count();
        // Allow Latin artist/song names, reject English-only or token Chinese fragments.
        return han >= 6 && han * 5 >= letters && !text.contains("发");
    }

    static Overview validate(Map<?, ?> raw, List<Source> sources) {
        if (raw == null || !(raw.get("sections") instanceof List<?> sections)
                || sections.isEmpty() || sections.size() > 2) return Overview.empty(Status.INVALID_RESPONSE);
        var validated = new ArrayList<Section>();
        var used = new LinkedHashSet<Integer>();
        var seenItems = new HashSet<String>();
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
                content = traditional(clean(content, 500));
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
                if (!yearsSupported(content, citations, sources) || !chineseProse(content)
                        || !seenItems.add(fingerprint(content))) continue;
                used.addAll(citations);
                cleanItems.add(new Item(content, List.copyOf(citations)));
            }
            if (!cleanItems.isEmpty()) validated.add(new Section(validated.isEmpty() ? "重點摘要" : "延伸資訊", cleanItems));
        }
        if (validated.isEmpty()) return Overview.empty(Status.INVALID_RESPONSE);
        return new Overview(Status.SUCCESS, validated,
                sources.stream().filter(s -> used.contains(s.id())).toList());
    }
}
