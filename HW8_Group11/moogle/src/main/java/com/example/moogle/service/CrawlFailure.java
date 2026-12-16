package com.example.moogle.service;

import java.io.IOException;

/**
 * Internal crawler failure classification.
 * Does not change the public API or shared DTOs.
 */
final class CrawlFailure extends IOException {

    enum Reason {
        ROBOTS_DENIED,
        ROBOTS_UNAVAILABLE,
        DNS_FAILED,
        RESPONSE_TOO_LARGE,
        HTTP_ERROR,
        TIMEOUT,
        DEADLINE_EXCEEDED,
        DEPTH_LIMIT,
        PAGE_LIMIT,
        CAPACITY_REJECTED,
        POLICY_BLOCKED,
        FETCH_FAILED
    }

    enum Stage {
        ROBOTS,
        ROOT,
        CHILD
    }

    private final Reason reason;
    private final Integer httpStatus;

    CrawlFailure(Reason reason) {
        this(reason, null);
    }

    CrawlFailure(Reason reason, Integer httpStatus) {
        super(reason.name());
        this.reason = reason;
        this.httpStatus = httpStatus;
    }

    Reason reason() {
        return reason;
    }

    Integer httpStatus() {
        return httpStatus;
    }
}