package com.example.moogle.service;

import java.net.URI;
import java.util.Locale;

final class CrawlUrls {
    private CrawlUrls() {}

    static URI canonical(String raw) {
        if (raw == null) return null;
        try {
            URI uri = URI.create(raw);
            if (!uri.isAbsolute()) return null;
            String host = uri.getHost();
            if (host == null || uri.getRawUserInfo() != null || uri.getPort() > 65535) return null;
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("https") && !scheme.equals("http")) return null;
            int port = uri.getPort();
            String authority = host.toLowerCase(Locale.ROOT);
            if (port >= 0 && port != (scheme.equals("https") ? 443 : 80)) authority += ":" + port;
            String path = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
            return URI.create(scheme + "://" + authority + path + query).normalize();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static URI resolve(URI base, String link) {
        try {
            // URI.resolve drops the last path segment for query-only references.
            if (link.startsWith("?")) return canonical(base.toString().split("\\?", 2)[0] + link);
            if (link.isEmpty()) return base;
            return canonical(base.resolve(link).toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
