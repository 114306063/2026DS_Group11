package com.example.moogle.ai;

import java.util.List;
import java.util.concurrent.Semaphore;
import org.springframework.web.bind.annotation.*;
import com.example.moogle.ai.AiOverviewModels.*;

/** Optional endpoint. Client evidence is untrusted; never triggers crawling or search. */
@RestController
@RequestMapping("/api/ai/overview")
public class AiOverviewController {
    private final AiOverviewService service;
    private final Semaphore slots = new Semaphore(1);
    private final boolean enabled;

    public AiOverviewController() {
        this(AiOverviewSettings.fromEnvironment());
    }
    private AiOverviewController(AiOverviewSettings settings) {
        this(new AiOverviewService(settings, new OllamaAiProvider(settings)), settings.enabled());
    }
    AiOverviewController(AiOverviewService service, boolean enabled) {
        this.service = service;
        this.enabled = enabled;
    }
    public record Request(String query, List<SearchInput> results) {}
    public record Availability(boolean enabled) {}

    @GetMapping
    public Availability availability() { return new Availability(enabled); }

    @PostMapping
    public Overview overview(@RequestBody Request request) {
        if (!enabled) return Overview.empty(Status.DISABLED);
        if (request == null || request.query() == null || request.query().isBlank()
                || request.query().length() > 400 || request.results() == null
                || request.results().size() > 5) return Overview.empty(Status.INSUFFICIENT_DATA);
        for (SearchInput row : request.results()) {
            if (row == null || tooLong(row.title(), 400) || tooLong(row.url(), 2048)
                    || tooLong(row.description(), 2000)) return Overview.empty(Status.INSUFFICIENT_DATA);
        }
        if (!slots.tryAcquire()) return Overview.empty(Status.BUSY);
        try { return service.summarize(request.query(), request.results()); }
        finally { slots.release(); }
    }
    private static boolean tooLong(String value, int max) { return value != null && value.length() > max; }
}
