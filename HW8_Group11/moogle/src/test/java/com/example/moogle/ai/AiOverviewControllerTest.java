package com.example.moogle.ai;

import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.example.moogle.ai.AiOverviewModels.*;
import static org.junit.jupiter.api.Assertions.*;

class AiOverviewControllerTest {
    private AiOverviewController controller(boolean enabled) {
        var settings = new AiOverviewSettings(enabled, "fixture", Duration.ofSeconds(2));
        var service = new AiOverviewService(settings, (q, sources) -> Map.of("sections", List.of(
                Map.of("heading", "Music", "items", List.of(Map.of("text", "這是一份音樂相關資料。", "sourceIds", List.of(1)))))));
        return new AiOverviewController(service, enabled);
    }
    private AiOverviewController.Request request() {
        return new AiOverviewController.Request("music", List.of(new SearchInput("Music", "https://example.com", "Evidence")));
    }
    @Test void disabled() { var c = controller(false); assertFalse(c.availability().enabled()); assertEquals(Status.DISABLED, c.overview(request()).status()); }
    @Test void valid() { var c = controller(true); assertTrue(c.availability().enabled()); assertEquals(Status.SUCCESS, c.overview(request()).status()); }
    @Test void rejectsInvalid() { var c = controller(true); assertEquals(Status.INSUFFICIENT_DATA, c.overview(new AiOverviewController.Request("", List.of())).status()); }
    @Test void rejectsOversized() { var c = controller(true); assertEquals(Status.INSUFFICIENT_DATA, c.overview(new AiOverviewController.Request("music", Collections.nCopies(6, request().results().get(0)))).status()); }
}
