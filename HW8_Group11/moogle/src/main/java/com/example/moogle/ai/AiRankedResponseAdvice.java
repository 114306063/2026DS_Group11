package com.example.moogle.ai;

import com.example.moogle.controller.SearchController;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.List;

/** Optional additive response header; original search JSON and ranking stay unchanged. */
@RestControllerAdvice(assignableTypes = SearchController.class)
public final class AiRankedResponseAdvice implements ResponseBodyAdvice<Object> {
    private static final System.Logger LOG = System.getLogger(AiRankedResponseAdvice.class.getName());
    private final AiSearchSnapshots snapshots;

    public AiRankedResponseAdvice(AiSearchSnapshots snapshots) { this.snapshots = snapshots; }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return snapshots.enabled() && returnType.getContainingClass() == SearchController.class
                && returnType.getMethod() != null && "ranked".equals(returnType.getMethod().getName());
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (!snapshots.enabled() || !(body instanceof List<?> rows) || rows.isEmpty()
                || !(request instanceof ServletServerHttpRequest servlet)) return body;
        try {
            var http = servlet.getServletRequest();
            String query = http.getParameter("q");
            String version = "1.2".equals(http.getParameter("version")) ? "1.2" : "1.1";
            response.getHeaders().setCacheControl("no-store");
            String id = snapshots.capture(http.getSession(true).getId(), query == null ? "" : query.trim(), version, rows);
            if (id != null) response.getHeaders().set(AiSearchSnapshots.HEADER, id);
        } catch (RuntimeException failure) {
            // Optional AI metadata must not prevent the ranked response from being delivered.
            LOG.log(System.Logger.Level.WARNING, "AI snapshot unavailable: " + failure.getClass().getSimpleName());
        }
        return body;
    }
}
