package com.researchagents.api.dto;

/** Output of the synthesis agent. */
public record SynthesisResult(String synthesis, String stopReason, Usage usage) {
}
