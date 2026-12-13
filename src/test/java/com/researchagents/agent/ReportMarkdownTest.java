package com.researchagents.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.ResearchReport.Conflict;
import com.researchagents.api.dto.ResearchReport.Finding;
import com.researchagents.api.dto.ResearchReport.Reference;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportMarkdownTest {

    private static ResearchReport report(List<Finding> findings, List<Conflict> conflicts) {
        return new ResearchReport("Juniors at work", "Hybrid works best [1].", findings, conflicts,
                "Medium confidence.",
                List.of(new Reference(1, "Study A", "https://example.org/a", "2026-04-14"),
                        new Reference(2, "Study B", "https://example.org/b", "")));
    }

    @Test
    void rendersEverySectionInOrder() {
        String md = ReportMarkdown.render(report(
                List.of(new Finding("Mentorship", "Office time helps feedback.", List.of(1))),
                List.of(new Conflict("Productivity", "Some report gains, others losses.", List.of(1, 2)))));

        assertThat(md).startsWith("# Juniors at work");
        assertThat(md.indexOf("## Executive Summary")).isLessThan(md.indexOf("## Findings"));
        assertThat(md.indexOf("## Findings")).isLessThan(md.indexOf("## Conflicting Evidence"));
        assertThat(md.indexOf("## Conflicting Evidence")).isLessThan(md.indexOf("## Confidence and Limitations"));
        assertThat(md.indexOf("## Confidence and Limitations")).isLessThan(md.indexOf("## References"));
        assertThat(md).contains("### Productivity", "Some report gains, others losses. [1, 2]");
    }

    @Test
    void writesEachThemeHeadingOnceForConsecutiveFindings() {
        String md = ReportMarkdown.render(report(List.of(
                new Finding("Mentorship", "Claim one.", List.of(1)),
                new Finding("Mentorship", "Claim two.", List.of(2)),
                new Finding("Skills", "Claim three.", List.of(1, 2))), List.of()));

        assertThat(md.split("### Mentorship", -1)).hasSize(2);
        assertThat(md).contains("Claim one. [1]", "Claim two. [2]", "### Skills", "Claim three. [1, 2]");
    }

    @Test
    void listsReferencesWithDateOnlyWhenKnownAndSaysWhenThereIsNoConflict() {
        String md = ReportMarkdown.render(report(List.of(new Finding("T", "Claim.", List.of(1, 2))), List.of()));

        assertThat(md).contains("[1] Study A. https://example.org/a (2026-04-14)")
                .contains("[2] Study B. https://example.org/b")
                .doesNotContain("https://example.org/b (")
                .contains("No conflicting evidence was found.");
    }

    @Test
    void writesNoBracketsForAClaimWithoutCitations() {
        assertThat(ReportMarkdown.citations(List.of())).isEmpty();
        assertThat(ReportMarkdown.citations(List.of(3))).isEqualTo(" [3]");
    }

    @Test
    void listsOpenGapsBeforeTheReferencesOnlyWhenThereAreSome() {
        ResearchReport withGaps = new ResearchReport("T", "S", List.of(), List.of(), "L",
                List.of("long-term maintainability", "security of AI-generated code"), List.of());

        assertThat(ReportMarkdown.render(withGaps))
                .contains("## Open Gaps\n\n- long-term maintainability\n- security of AI-generated code\n\n## References");
        assertThat(ReportMarkdown.render(new ResearchReport("T", "S", List.of(), List.of(), "L", List.of())))
                .doesNotContain("Open Gaps");
    }
}
