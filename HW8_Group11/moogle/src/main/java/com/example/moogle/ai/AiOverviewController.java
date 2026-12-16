package com.example.moogle.ai;

import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import com.example.moogle.ai.AiOverviewModels.*;

/** Optional endpoint. Only server-owned evidence is accepted; never re-runs search. */
@RestController
@RequestMapping("/api/ai/overview")
public class AiOverviewController {
    private final AiOverviewService service;
    private final AiSearchSnapshots snapshots;
    private final Semaphore slots = new Semaphore(1);
    private final boolean enabled;

    @Autowired
    public AiOverviewController(AiSearchSnapshots snapshots) {
        this(AiOverviewSettings.fromEnvironment(), snapshots);
    }
    private AiOverviewController(AiOverviewSettings settings, AiSearchSnapshots snapshots) {
        this(new AiOverviewService(settings, new OllamaAiProvider(settings)), settings.enabled(), snapshots);
    }
    AiOverviewController(AiOverviewService service, boolean enabled, AiSearchSnapshots snapshots) {
        this.service = service;
        this.enabled = enabled && snapshots.enabled();
        this.snapshots = snapshots;
    }
    public record Request(String searchId) {}
    public record Availability(boolean enabled) {}

    @GetMapping
    public Availability availability() { return new Availability(enabled); }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public Overview overview(@RequestBody(required = false) Request request, HttpServletRequest http) {
        if (!enabled) return Overview.empty(Status.DISABLED);
        var session = http.getSession(false);
        if (request == null || session == null) return Overview.empty(Status.INSUFFICIENT_DATA);
        var evidence = snapshots.lookup(session.getId(), request.searchId());
        if (evidence == null) return Overview.empty(Status.INSUFFICIENT_DATA);
        if (!slots.tryAcquire()) return Overview.empty(Status.BUSY);
        try { return service.summarize(evidence.query(), evidence.version(), evidence.rows()); }
        finally { slots.release(); }
    }
}
