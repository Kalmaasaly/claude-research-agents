package com.researchagents.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ResearchRequest(@NotBlank @Size(max = 2000) String question) {

    public String normalizedQuestion() {
        return question.strip();
    }
}
