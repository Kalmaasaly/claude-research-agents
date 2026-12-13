package com.researchagents.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * Output of the fact-check agent: how many cited claims matched what their sources say.
 *
 * @param claimsChecked number of (finding, citation) pairs checked
 * @param supported     pairs whose source summary supports the claim
 * @param unverifiable  pairs the evidence cannot settle (source not in the evidence, or too little detail)
 * @param issues        claims that do not match their cited source
 * @param corrected     true if the report agent fixed the issues and the corrected report was kept
 * @param usage         tokens and estimated cost of the check (not of the correction)
 */
public record FactCheckResult(
        @JsonProperty("claims_checked") int claimsChecked,
        int supported,
        int unverifiable,
        List<Issue> issues,
        boolean corrected,
        Usage usage) {

    public FactCheckResult {
        issues = issues == null ? List.of() : List.copyOf(issues);
        usage = usage == null ? Usage.NONE : usage;
    }

    public FactCheckResult withCorrected(boolean value) {
        return new FactCheckResult(claimsChecked, supported, unverifiable, issues, value, usage);
    }

    /**
     * One claim that its cited source does not back up.
     *
     * @param finding     1-based number of the finding in the report
     * @param citation    the reference number that was checked
     * @param verdict     {@code contradicted}, {@code overstated} or {@code wrong_source}
     * @param explanation what the source summary actually says, in one sentence
     */
    public record Issue(int finding, int citation, String verdict, String explanation) {

        /** The issue as one line for the report agent. */
        public String describe() {
            return "Finding " + finding + ", citation [" + citation + "]: " + verdict + ". " + explanation;
        }
    }
}
