package com.example.moogle.service;

import com.example.moogle.model.SubPageScore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Result tags (member D), following INTERFACE.md v1.1.
 *
 * <p>Domain tags come from {@code data/music_sites.csv} (columns {@code host,tag}, owned by B):
 * a tag applies when the URL host equals a listed host or is a subdomain of it (dot boundary,
 * so {@code fakeexample.com} does not match {@code example.com}). "內容完整" is added for a
 * scored, non-partial result with at least one sub-page whose own score is above 0. Tags are
 * ordered 歌詞網站, 串流平台, 音樂百科, 內容完整, de-duplicated and capped at three.
 *
 * <p>Tags are decoration, so a missing or invalid CSV never makes {@link #getTags} fail: the
 * whole file is rejected (no partial load), one warning is logged, and only the
 * completeness tag remains available. The load happens once and is not retried.
 */
@Service
public class TagService {
    private static final Logger LOG = LoggerFactory.getLogger(TagService.class);

    private static final String RESOURCE = "/data/music_sites.csv";
    private static final String HEADER = "host,tag";
    private static final String CONTENT_COMPLETE = "內容完整";
    /** Domain tags in their contract order. */
    private static final List<String> DOMAIN_TAG_ORDER = List.of("歌詞網站", "串流平台", "音樂百科");
    private static final Set<String> DOMAIN_TAGS = Set.copyOf(DOMAIN_TAG_ORDER);
    private static final int MAX_TAGS = 3;
    private static final Pattern HOST = Pattern.compile("[a-z0-9-]+(\\.[a-z0-9-]+)+");

    private final Supplier<InputStream> resource;
    private volatile Map<String, String> siteTags;

    public TagService() {
        this(() -> TagService.class.getResourceAsStream(RESOURCE));
    }

    // Test seam: production always uses the canonical classpath resource.
    TagService(Supplier<InputStream> resource) {
        this.resource = resource;
    }

    public List<String> getTags(String url, boolean scored, boolean partial, List<SubPageScore> subPages) {
        Set<String> matched = new HashSet<>();
        String host = hostOf(url);
        if (host != null) {
            for (Map.Entry<String, String> site : siteTags().entrySet()) {
                String listed = site.getKey();
                if (host.equals(listed) || host.endsWith("." + listed)) {
                    matched.add(site.getValue());
                }
            }
        }

        List<String> tags = new ArrayList<>();
        for (String tag : DOMAIN_TAG_ORDER) {
            if (matched.contains(tag)) {
                tags.add(tag);
            }
        }
        if (scored && !partial && hasPositiveSubPage(subPages)) {
            tags.add(CONTENT_COMPLETE);
        }
        return List.copyOf(tags.subList(0, Math.min(tags.size(), MAX_TAGS)));
    }

    private static boolean hasPositiveSubPage(List<SubPageScore> subPages) {
        return subPages != null && subPages.stream().anyMatch(page -> page.pageScore() > 0);
    }

    /** Lower-cased host of an http(s) URL, or null for anything else or malformed input. */
    private static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return null;
            }
            String host = uri.getHost();
            if (host == null) {
                return null;
            }
            host = host.toLowerCase(Locale.ROOT);
            return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private Map<String, String> siteTags() {
        Map<String, String> loaded = siteTags;
        if (loaded == null) {
            synchronized (this) {
                loaded = siteTags;
                if (loaded == null) {
                    loaded = loadSiteTags();
                    siteTags = loaded;
                }
            }
        }
        return loaded;
    }

    private Map<String, String> loadSiteTags() {
        try {
            return parseSiteTags();
        } catch (IOException | RuntimeException exception) {
            LOG.warn("Domain tags are disabled because {} cannot be used: {}", RESOURCE, exception.getMessage());
            return Map.of();
        }
    }

    private Map<String, String> parseSiteTags() throws IOException {
        InputStream stream = resource.get();
        if (stream == null) {
            throw new IllegalStateException("Missing resource: " + RESOURCE);
        }
        Map<String, String> sites = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder()))) {
            String line = reader.readLine();
            if (line != null && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            if (!HEADER.equals(line)) {
                throw invalid(1, "expected header " + HEADER);
            }
            int number = 1;
            while ((line = reader.readLine()) != null) {
                number++;
                if (line.isBlank()) {
                    continue;
                }
                if (line.indexOf('"') >= 0) {
                    throw invalid(number, "quoted CSV is not supported");
                }
                String[] columns = line.split(",", -1);
                if (columns.length != 2) {
                    throw invalid(number, "expected two columns");
                }
                String host = columns[0].trim().toLowerCase(Locale.ROOT);
                String tag = columns[1].trim();
                if (!HOST.matcher(host).matches()) {
                    throw invalid(number, "invalid host");
                }
                if (!DOMAIN_TAGS.contains(tag)) {
                    throw invalid(number, "unknown tag");
                }
                if (sites.putIfAbsent(host, tag) != null) {
                    throw invalid(number, "duplicate host");
                }
            }
        }
        if (sites.isEmpty()) {
            throw invalid(1, "no site data");
        }
        return Map.copyOf(sites);
    }

    private static IllegalStateException invalid(int line, String reason) {
        return new IllegalStateException("Invalid " + RESOURCE + " at line " + line + ": " + reason);
    }
}