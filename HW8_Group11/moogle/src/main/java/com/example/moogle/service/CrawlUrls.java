package com.example.moogle.service;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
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
            // Decode unreserved escapes before resolving dot segments so repeated visits use one key.
            String resource = normalizeEscapes(path + query);
            if (resource == null) return null;
            String origin = scheme + "://" + authority;
            URI normalized = URI.create(origin + resource).normalize();

            // URI.normalize() retains excess parents, but curl stops at the root.
            String normalizedPath = normalized.getRawPath();
            int start = 0;
            while (normalizedPath.startsWith("/../", start)) start += 3;
            String remaining = normalizedPath.substring(start);
            if (remaining.equals("/..")) remaining = "/";
            else if (start == 0) return normalized;
            String rawQuery = normalized.getRawQuery();
            return URI.create(origin + remaining + (rawQuery == null ? "" : "?" + rawQuery));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // RFC 9309 §2.2.2: decode only unreserved ASCII. Encoded delimiters
    // and wildcard characters must remain distinct from rule syntax.
    static String normalizeEscapes(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder result = new StringBuilder(bytes.length);
        HexFormat hex = HexFormat.of().withUpperCase();
        for (int i = 0; i < bytes.length; i++) {
            int octet = Byte.toUnsignedInt(bytes[i]);
            if (octet == '%') {
                if (i + 2 >= bytes.length || !HexFormat.isHexDigit(bytes[i + 1])
                        || !HexFormat.isHexDigit(bytes[i + 2])) return null;
                octet = HexFormat.fromHexDigit(bytes[i + 1]) * 16 + HexFormat.fromHexDigit(bytes[i + 2]);
                i += 2;
                if (octet < 128 && (Character.isLetterOrDigit(octet) || "-._~".indexOf(octet) >= 0)) {
                    result.append((char) octet);
                    continue;
                }
            } else if (octet > 32 && octet < 127) {
                result.append((char) octet);
                continue;
            }
            result.append('%').append(hex.toHexDigits((byte) octet));
        }
        return result.toString();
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
