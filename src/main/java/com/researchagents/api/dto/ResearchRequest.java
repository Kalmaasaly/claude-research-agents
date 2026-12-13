package com.researchagents.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * @param question  the research question
 * @param factCheck run the fact-check agent on the report; {@code null} uses
 *                  {@code research.fact-check.enabled}. Lets the same question run with and without it.
 */
public record ResearchRequest(@NotBlank @Size(max = 2000) String question, Boolean factCheck) {

    public ResearchRequest(String question) {
        this(question, null);
    }

    public String normalizedQuestion() {
        return question.strip();
    }
}
