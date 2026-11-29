package com.researchagents.api.dto;

import java.util.List;

/** Output of the search agent. */
public record SearchResult(
        String report,
        List<String> queries,
        List<Source> sources,
        String stopReason,
        int modelCalls,
        Usage usage) {
}
