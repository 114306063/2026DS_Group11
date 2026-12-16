package com.example.moogle.ai;

import java.util.List;
import java.util.Map;
import com.example.moogle.ai.AiOverviewModels.Source;

/** Receives only bounded search evidence, never a crawler or ranking service. */
@FunctionalInterface
public interface AiProvider {
    Map<?, ?> generate(String query, List<Source> sources) throws Exception;
}
