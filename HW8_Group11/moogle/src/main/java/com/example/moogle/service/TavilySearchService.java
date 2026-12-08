package com.example.moogle.service;

import com.example.moogle.model.SearchCandidate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.*;

import java.net.SocketTimeoutException;
import java.util.*;

@Service
public class TavilySearchService {
    private final boolean enabled;
    private final String apiKey;
    private final RestTemplate client;

    @Autowired
    public TavilySearchService(@Value("${tavily.enabled:false}") boolean enabled,
                               @Value("${tavily.apiKey:}") String apiKey) {
        this(enabled, apiKey, clientWithTimeouts());
    }

    TavilySearchService(boolean enabled, String apiKey, RestTemplate client) {
        this.enabled = enabled;
        this.apiKey = apiKey;
        this.client = client;
    }

    private static RestTemplate clientWithTimeouts() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        return new RestTemplate(factory);
    }

    // The integration layer can distinguish the three failures without parsing messages.
    static class SearchFailure extends RuntimeException {
        final HttpStatus status;
        SearchFailure(HttpStatus status) {
            super(status.getReasonPhrase());
            this.status = status;
        }
    }

    private List<?> results(String query) {
        if (!enabled || apiKey.isBlank()) {
            throw new SearchFailure(HttpStatus.SERVICE_UNAVAILABLE);
        }
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);
        var request = new HttpEntity<>(Map.of("query", query, "max_results", 10), headers);
        try {
            Map<?, ?> body = client.postForObject("https://api.tavily.com/search", request, Map.class);
            if (body != null && body.get("results") instanceof List<?> items) {
                return items;
            }
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 504 || e.getStatusCode().value() == 408) {
                throw new SearchFailure(HttpStatus.GATEWAY_TIMEOUT);
            }
        } catch (RestClientException e) {
            if (e.getMostSpecificCause() instanceof SocketTimeoutException) {
                throw new SearchFailure(HttpStatus.GATEWAY_TIMEOUT);
            }
        }
        throw new SearchFailure(HttpStatus.BAD_GATEWAY);
    }

    public List<SearchCandidate> searchCandidates(String query) {
        List<?> raw = results(query);
        var candidates = new ArrayList<SearchCandidate>();
        var seen = new HashSet<String>();
        for (int i = 0; i < Math.min(10, raw.size()); i++) {
            if (!(raw.get(i) instanceof Map<?, ?> row) || !(row.get("url") instanceof String url)) continue;
            var canonical = CrawlUrls.canonical(url);
            if (canonical != null && seen.add(canonical.toASCIIString())) {
                candidates.add(new SearchCandidate(string(row.get("title")), url,
                        string(row.get("content")), i + 1));
            }
        }
        return List.copyOf(candidates);
    }

    private static String string(Object value) {
        return value instanceof String text ? text : "";
    }

    public Map<String, String> search(String query) {
        var legacy = new LinkedHashMap<String, String>();
        try {
            for (Object item : results(query)) {
                if (item instanceof Map<?, ?> row && !string(row.get("title")).isEmpty()
                        && !string(row.get("url")).isEmpty()) {
                    legacy.put(string(row.get("title")), string(row.get("url")));
                }
            }
        } catch (SearchFailure ignored) {
            // The original endpoint represents upstream errors as an empty map.
        }
        return legacy;
    }
}
