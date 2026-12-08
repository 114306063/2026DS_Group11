package com.example.moogle.service;

import java.net.URI;
import java.util.*;

final class CrawlRobots {
    private record Rule(String path, boolean allow) {}
    private final List<Rule> rules;
    private CrawlRobots(List<Rule> rules) { this.rules = rules; }

    static CrawlRobots parse(String body) {
        var specific = new ArrayList<Rule>();
        var wildcard = new ArrayList<Rule>();
        Set<String> agents = new HashSet<>();
        boolean groupStarted = false, matchesBot = false;
        for (String line : body.replace("\uFEFF", "").split("\\R")) {
            String[] field = line.split("#", 2)[0].split(":", 2);
            if (field.length != 2) continue;
            String name = field[0].trim().toLowerCase(Locale.ROOT);
            String value = field[1].trim();
            if (name.equals("user-agent")) {
                if (groupStarted) agents.clear();
                groupStarted = false;
                agents.add(value.toLowerCase(Locale.ROOT));
                matchesBot |= agents.contains("mooglebot");
            } else if (name.equals("disallow") || name.equals("allow") || name.equals("crawl-delay")) {
                groupStarted = true;
                if (value.isEmpty()) continue;
                Rule rule = name.equals("crawl-delay") ? new Rule("/", false) :
                        new Rule(value, name.equals("allow"));
                if (agents.contains("*")) wildcard.add(rule);
                if (agents.contains("mooglebot")) specific.add(rule);
            }
        }
        return new CrawlRobots(matchesBot ? specific : wildcard);
    }

    boolean allows(URI uri) {
        String target = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        int best = -1;
        boolean permitted = true;
        for (Rule rule : rules) {
            // Ambiguous encodings or unsupported wildcard syntax: give the
            // restrictive directive precedence and skip an uncertain allow.
            boolean complex = rule.path.contains("%") || target.contains("%")
                    || !rule.path.chars().allMatch(c -> c < 128);
            if (complex) {
                if (!rule.allow) return false;
                continue;
            }
            String pattern = rule.path;
            if (!matches(pattern, target)) continue;
            int length = pattern.length();
            if (length > best || (length == best && rule.allow)) {
                best = length;
                permitted = rule.allow;
            }
        }
        return permitted;
    }

    private static boolean matches(String pattern, String target) {
        boolean anchored = pattern.endsWith("$");
        if (anchored) pattern = pattern.substring(0, pattern.length() - 1);
        String[] parts = pattern.split("\\*", -1);
        if (parts.length == 1) return anchored ? target.equals(pattern) : target.startsWith(pattern);
        if (!target.startsWith(parts[0])) return false;
        int pos = parts[0].length();
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            if (anchored && i == parts.length - 1) {
                return target.length() - pos >= part.length() && target.endsWith(part);
            }
            int found = target.indexOf(part, pos);
            if (found < 0) return false;
            pos = found + part.length();
        }
        return true;
    }
}
