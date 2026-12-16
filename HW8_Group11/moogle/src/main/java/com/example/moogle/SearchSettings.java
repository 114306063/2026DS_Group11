package com.example.moogle;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Objects;

@ConfigurationProperties("moogle.search")
public record SearchSettings(long deadlineMs, Crawl crawl, Cache cache) {

    public SearchSettings {
        if (deadlineMs < 1) {
            throw new IllegalArgumentException("Search deadline must be positive");
        }
        Objects.requireNonNull(crawl, "crawl");
        Objects.requireNonNull(cache, "cache");
    }

    public record Crawl(int perQuery, int globalWorkers, int queueCapacity) {
        public Crawl {
            if (perQuery < 1 || globalWorkers < perQuery || queueCapacity < 1) {
                throw new IllegalArgumentException("Crawl limits must be positive and per-query must not exceed global workers");
            }
        }
    }

    public record Cache(int capacity, long ttlSeconds) {
        public Cache {
            if (capacity < 1 || ttlSeconds < 1) {
                throw new IllegalArgumentException("Cache capacity and TTL must be positive");
            }
        }
    }
}
