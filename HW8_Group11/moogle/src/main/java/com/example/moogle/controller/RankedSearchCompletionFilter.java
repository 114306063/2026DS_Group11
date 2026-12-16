package com.example.moogle.controller;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.function.IntConsumer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Records ranked history after the synchronous HTTP response has been written. */
@Component
final class RankedSearchCompletionFilter extends OncePerRequestFilter {
    private static final String COMPLETION = RankedSearchCompletionFilter.class.getName() + ".completion";

    static void onCompletion(HttpServletRequest request, IntConsumer completion) {
        request.setAttribute(COMPLETION, completion);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean delivered = false;
        try {
            chain.doFilter(request, response);
            if (request.getAttribute(COMPLETION) != null && response.getStatus() == HttpServletResponse.SC_OK) {
                response.flushBuffer();
            }
            delivered = true;
        } finally {
            if (request.getAttribute(COMPLETION) instanceof IntConsumer completion) {
                completion.accept(delivered ? response.getStatus() : HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            }
        }
    }
}
