package com.example.moogle.ai;

import java.util.List;

/** Private AI feature types; not the shared ranking DTO or public HTTP contract. */
public final class AiOverviewModels {
    private AiOverviewModels() {}

    public record SearchInput(String title, String url, String description) {}
    public record Source(int id, String title, String url, String description) {}
    public record Item(String text, List<Integer> sourceIds) {
        public Item { sourceIds = List.copyOf(sourceIds); }
    }
    public record Section(String heading, List<Item> items) {
        public Section { items = List.copyOf(items); }
    }
    public enum Status { SUCCESS, DISABLED, INSUFFICIENT_DATA, INVALID_RESPONSE, UNAVAILABLE, TIMEOUT, BUSY }
    public record Overview(Status status, List<Section> sections, List<Source> sources) {
        public Overview {
            sections = List.copyOf(sections);
            sources = List.copyOf(sources);
        }
        static Overview empty(Status status) { return new Overview(status, List.of(), List.of()); }
    }
}
