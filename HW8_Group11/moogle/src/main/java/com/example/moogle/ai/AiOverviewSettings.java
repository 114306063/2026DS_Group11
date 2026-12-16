package com.example.moogle.ai;

import java.time.Duration;
import java.util.Map;

/** Explicit opt-in; no application.properties changes or automatic Spring wiring. */
public record AiOverviewSettings(boolean enabled, String model, Duration timeout) {
    public AiOverviewSettings {
        if (model == null || !model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
            throw new IllegalArgumentException("Invalid AI model name");
        }
        if (timeout == null || timeout.compareTo(Duration.ofMillis(100)) < 0
                || timeout.compareTo(Duration.ofSeconds(120)) > 0) {
            throw new IllegalArgumentException("AI timeout outside 100–120000 ms");
        }
    }
    public static AiOverviewSettings fromEnvironment() {
        return from(System.getenv());
    }
    static AiOverviewSettings from(Map<String, String> env) {
        return new AiOverviewSettings(
                Boolean.parseBoolean(env.getOrDefault("MOOGLE_AI_ENABLED", "false")),
                env.getOrDefault("MOOGLE_AI_MODEL", "qwen2.5:3b"),
                Duration.ofMillis(Long.parseLong(env.getOrDefault("MOOGLE_AI_TIMEOUT_MS", "30000"))));
    }
}
