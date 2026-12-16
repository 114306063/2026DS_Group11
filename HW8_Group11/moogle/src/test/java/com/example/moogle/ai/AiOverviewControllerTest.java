package com.example.moogle.ai;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.example.moogle.ai.AiOverviewModels.*;
import com.example.moogle.model.SearchResult;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import static org.junit.jupiter.api.Assertions.*;

class AiOverviewControllerTest {
    private final AtomicInteger calls = new AtomicInteger();
    private final MockHttpSession session = new MockHttpSession();
    private final MockHttpServletRequest http = new MockHttpServletRequest();
    private final AiSearchSnapshots snapshots = new AiSearchSnapshots(true, 8,
            TimeUnit.MINUTES.toNanos(10), System::nanoTime);

    AiOverviewControllerTest() { http.setSession(session); }

    private AiOverviewController controller(boolean enabled) {
        var settings = new AiOverviewSettings(enabled, "fixture", Duration.ofSeconds(2));
        var service = new AiOverviewService(settings, (q, sources) -> {
            calls.incrementAndGet();
            assertEquals("music", q);
            assertEquals("https://example.com/music", sources.get(0).url());
            assertEquals("Trusted search evidence", sources.get(0).description());
            return Map.of("sections", List.of(Map.of("heading", "Music", "items", List.of(
                    Map.of("text", "這是一份音樂相關資料。", "sourceIds", List.of(1))))));
        });
        return new AiOverviewController(service, enabled, snapshots);
    }
    private AiOverviewController.Request request() {
        var row = new SearchResult("Music", "https://example.com/music", "Trusted search evidence", 1,
                null, null, true, false, List.of(), List.of());
        return new AiOverviewController.Request(snapshots.capture(session.getId(), "music", "1.1", List.of(row)));
    }
    @Test void disabled() {
        var c = controller(false);
        assertFalse(c.availability().enabled());
        assertEquals(Status.DISABLED, c.overview(request(), http).status());
        assertEquals(0, calls.get());
    }
    @Test void validAndBoundToServerEvidence() {
        var c = controller(true);
        assertTrue(c.availability().enabled());
        var result = c.overview(request(), http);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals("https://example.com/music", result.sources().get(0).url());
        assertEquals(1, calls.get());
    }
    @Test void rejectsMissingAndForgedIdentifiers() {
        var c = controller(true);
        assertEquals(Status.INSUFFICIENT_DATA, c.overview(null, http).status());
        assertEquals(Status.INSUFFICIENT_DATA, c.overview(new AiOverviewController.Request(null), http).status());
        assertEquals(Status.INSUFFICIENT_DATA, c.overview(new AiOverviewController.Request("x".repeat(1000)), http).status());
        assertEquals(Status.INSUFFICIENT_DATA, c.overview(new AiOverviewController.Request(java.util.UUID.randomUUID().toString()), http).status());
        assertEquals(0, calls.get());
    }
    @Test void rejectsDifferentSessionAndNoSession() {
        var c = controller(true);
        var request = request();
        var other = new MockHttpServletRequest();
        assertEquals(Status.INSUFFICIENT_DATA, c.overview(request, other).status());
        other.setSession(new MockHttpSession());
        assertEquals(Status.INSUFFICIENT_DATA, c.overview(request, other).status());
        assertEquals(0, calls.get());
    }
    @Test void differentSearchIdsCanReuseIdenticalEvidenceCache() {
        var c = controller(true);
        var a = request();
        var b = request();
        assertNotEquals(a.searchId(), b.searchId());
        assertEquals(Status.SUCCESS, c.overview(a, http).status());
        assertEquals(Status.SUCCESS, c.overview(b, http).status());
        assertEquals(1, calls.get());
    }
}
