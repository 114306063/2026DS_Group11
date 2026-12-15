package com.example.moogle.model;

import java.util.List;

public record CrawlBatch(List<CrawlResult> results, boolean deadlineExceeded, boolean capacityRejected) {
    public CrawlBatch {
        results = List.copyOf(results);
    }
}
