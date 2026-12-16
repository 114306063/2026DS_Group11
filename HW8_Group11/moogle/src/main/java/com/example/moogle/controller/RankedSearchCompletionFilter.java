package com.example.moogle.controller;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Measures the ranked HTTP request and records history after writing the response. */
@Component
final class RankedSearchCompletionFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(RankedSearchCompletionFilter.class);
    private static final String COMPLETION = RankedSearchCompletionFilter.class.getName() + ".completion";
    private static final String RESPONSE_READY = RankedSearchCompletionFilter.class.getName() + ".responseReady";

    static void onCompletion(HttpServletRequest request, IntConsumer completion) {
        request.setAttribute(COMPLETION, completion);
    }

    static void relatedKeywordsElapsed(long elapsedNanos) {
        LOG.atInfo().addKeyValue("requestId", MDC.get("rankedRequestId"))
                .addKeyValue("stage", "related_keywords")
                .addKeyValue("elapsedMicros", TimeUnit.NANOSECONDS.toMicros(elapsedNanos)).log("ranked_stage");
    }

    static void responseReady(HttpServletRequest request) {
        request.setAttribute(RESPONSE_READY, System.nanoTime());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().equals(request.getContextPath() + "/api/search/ranked")
                || !"1.2".equals(request.getParameter("version"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long started = System.nanoTime();
        String requestId = UUID.randomUUID().toString();
        boolean delivered = false;
        try (var ignored = MDC.putCloseable("rankedRequestId", requestId)) {
            chain.doFilter(request, response);
            response.flushBuffer();
            delivered = true;
        } finally {
            long ended = System.nanoTime();
            int status = delivered ? response.getStatus() : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            if (request.getAttribute(COMPLETION) instanceof IntConsumer completion) {
                completion.accept(status);
            }
            Long writeMs = request.getAttribute(RESPONSE_READY) instanceof Long ready
                    ? TimeUnit.NANOSECONDS.toMillis(ended - ready) : null;
            LOG.atInfo().addKeyValue("requestId", requestId).addKeyValue("status", status)
                    .addKeyValue("elapsedMs", TimeUnit.NANOSECONDS.toMillis(ended - started))
                    .addKeyValue("serializeAndWriteMs", writeMs).log("ranked_http_finished");
        }
    }
}
