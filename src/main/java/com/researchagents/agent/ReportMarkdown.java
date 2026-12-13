package com.researchagents.agent;

import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.ResearchReport.Conflict;
import com.researchagents.api.dto.ResearchReport.Finding;
import com.researchagents.api.dto.ResearchReport.Reference;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** Renders a structured {@link ResearchReport} as the Markdown report returned to the user. */
final class ReportMarkdown {

    private ReportMarkdown() {
    }

    static String render(ResearchReport report) {
        StringBuilder md = new StringBuilder();
        md.append("# ").append(report.title().strip()).append("\n\n");

        md.append("## Executive Summary\n\n").append(report.executiveSummary().strip()).append("\n\n");

        md.append("## Findings\n\n");
        String theme = null;
        for (Finding finding : report.findings()) {
            String current = finding.theme() == null ? "" : finding.theme().strip();
            if (!current.isEmpty() && !Objects.equals(current, theme)) {
                md.append("### ").append(current).append("\n\n");
            }
            theme = current;
            md.append(finding.claim().strip()).append(citations(finding.citations())).append("\n\n");
        }

        md.append("## Conflicting Evidence\n\n");
        if (report.conflictingEvidence().isEmpty()) {
            md.append("No conflicting evidence was found.\n\n");
        }
        for (Conflict conflict : report.conflictingEvidence()) {
            md.append("### ").append(conflict.topic().strip()).append("\n\n")
                    .append(conflict.description().strip()).append(citations(conflict.citations())).append("\n\n");
        }

        md.append("## Confidence and Limitations\n\n").append(report.confidenceAndLimitations().strip()).append("\n\n");

        if (!report.openGaps().isEmpty()) {
            md.append("## Open Gaps\n\n");
            report.openGaps().forEach(gap -> md.append("- ").append(gap.strip()).append('\n'));
            md.append('\n');
        }

        md.append("## References\n\n");
        for (Reference reference : report.references()) {
            md.append('[').append(reference.number()).append("] ").append(reference.title().strip())
                    .append(". ").append(reference.url().strip());
            if (reference.published() != null && !reference.published().isBlank()) {
                md.append(" (").append(reference.published().strip()).append(')');
            }
            md.append("\n\n");
        }
        return md.toString().strip();
    }

    /** {@code [1]} or {@code [2, 3]}; empty when there is no citation. */
    static String citations(List<Integer> numbers) {
        if (numbers.isEmpty()) {
            return "";
        }
        return numbers.stream().map(String::valueOf).collect(Collectors.joining(", ", " [", "]"));
    }
}
