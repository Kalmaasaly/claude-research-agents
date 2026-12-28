package com.researchagents.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.ResearchReport.Conflict;
import com.researchagents.api.dto.ResearchReport.Finding;
import com.researchagents.api.dto.ResearchReport.Reference;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportValidatorTest {

    private static final Reference A = new Reference(1, "Study A", "https://example.org/a", "");
    private static final Reference B = new Reference(2, "Study B", "http://example.org/b", "2026");

    private static ResearchReport report(List<Finding> findings, List<Conflict> conflicts, List<Reference> refs) {
        return new ResearchReport("Title", "Summary", findings, conflicts, "Limitations", refs);
    }

    private static Finding finding(String claim, Integer... citations) {
        return new Finding("Theme", claim, List.of(citations));
    }

    @Test
    void aCorrectReportHasNoProblems() {
        ResearchReport report = report(
                List.of(finding("Office time helps feedback.", 1)),
                List.of(new Conflict("Productivity", "Gains versus losses.", List.of(1, 2))),
                List.of(A, B));

        assertThat(ReportValidator.validate(report)).isEmpty();
    }

    @Test
    void check1_aReportWithoutFindingsIsFlagged() {
        assertThat(ReportValidator.validate(report(List.of(), List.of(), List.of())))
                .containsExactly("The report has no findings.");
    }

    @Test
    void check2_aFindingWithoutCitationIsFlagged() {
        ResearchReport report = report(
                List.of(finding("Cited claim.", 1), finding("Unsourced claim.")), List.of(), List.of(A));

        assertThat(ReportValidator.validate(report))
                .containsExactly("Finding 2 (\"Unsourced claim.\") has no citation.");
    }

    @Test
    void check3_aCitationThatPointsToNoReferenceIsFlagged() {
        ResearchReport report = report(
                List.of(finding("Claim.", 1, 7)),
                List.of(new Conflict("Topic", "Positions.", List.of(9))),
                List.of(A));

        assertThat(ReportValidator.validate(report)).containsExactly(
                "Finding 1 (\"Claim.\") cites [7], which is not in the references.",
                "Conflict 1 (\"Topic\") cites [9], which is not in the references.");
    }

    @Test
    void check4_aReferenceThatIsNeverCitedIsFlagged() {
        ResearchReport report = report(List.of(finding("Claim.", 1)), List.of(), List.of(A, B));

        assertThat(ReportValidator.validate(report)).containsExactly("Reference [2] is never cited.");
    }

    @Test
    void check4_aReferenceCitedOnlyInConflictingEvidenceCounts() {
        ResearchReport report = report(
                List.of(finding("Claim.", 1)),
                List.of(new Conflict("Topic", "Positions.", List.of(2))),
                List.of(A, B));

        assertThat(ReportValidator.validate(report)).isEmpty();
    }

    @Test
    void check5_malformedUrlsAreFlagged() {
        List<Reference> refs = List.of(
                new Reference(1, "No scheme", "example.org/a", ""),
                new Reference(2, "Wrong scheme", "ftp://example.org/b", ""),
                new Reference(3, "Empty", "", ""),
                new Reference(4, "Spaces", "https://example.org/a b", ""),
                new Reference(5, "No host", "https://", ""));
        ResearchReport report = report(List.of(finding("Claim.", 1, 2, 3, 4, 5)), List.of(), refs);

        assertThat(ReportValidator.validate(report)).containsExactly(
                "Reference [1] has a malformed URL: \"example.org/a\".",
                "Reference [2] has a malformed URL: \"ftp://example.org/b\".",
                "Reference [3] has a malformed URL: \"\".",
                "Reference [4] has a malformed URL: \"https://example.org/a b\".",
                "Reference [5] has a malformed URL: \"https://\".");
    }

    @Test
    void check6_theSameSourceListedTwiceIsFlagged() {
        List<Reference> refs = List.of(
                new Reference(1, "Meta-analysis", "https://example.org/meta", ""),
                new Reference(2, "Article", "https://example.org/article", ""),
                new Reference(3, "Meta-analysis again", "https://www.Example.org/meta/", ""));
        ResearchReport report = report(List.of(finding("Claim.", 1, 2, 3)), List.of(), refs);

        assertThat(ReportValidator.validate(report)).containsExactly(
                "Reference [3] has the same URL as reference [1]; merge them into one reference.");
    }

    @Test
    void check6_twoReferencesWithTheSameNumberAreFlagged() {
        List<Reference> refs = List.of(
                new Reference(1, "Study A", "https://example.org/a", ""),
                new Reference(1, "Study B", "https://example.org/b", ""));
        ResearchReport report = report(List.of(finding("Claim.", 1)), List.of(), refs);

        assertThat(ReportValidator.validate(report)).containsExactly(
                "Reference number [1] is used by 2 references; each reference needs its own number.");
    }

    @Test
    void check7_aUrlThatNoSearchReturnedIsFlagged() {
        ResearchReport report = report(List.of(finding("Claim.", 1, 2)), List.of(), List.of(A, B));

        assertThat(ReportValidator.validate(report, List.of("https://example.org/a"))).singleElement().asString()
                .startsWith("Reference [2] has a URL that no web search returned: \"http://example.org/b\".");
    }

    @Test
    void check7_ignoresCaseWwwTrailingSlashAndFragment() {
        ResearchReport report = report(List.of(finding("Claim.", 1)), List.of(),
                List.of(new Reference(1, "Study A", "https://www.Example.org/a/#results", "")));

        assertThat(ReportValidator.validate(report, List.of("http://example.org/a"))).isEmpty();
    }

    @Test
    void reportsEveryProblemAtOnceAndShortensLongClaims() {
        String longClaim = "A very long claim that goes on and on about junior developers and their careers.";
        ResearchReport report = report(
                List.of(finding(longClaim), finding("Claim.", 3)),
                List.of(),
                List.of(new Reference(1, "Study", "not a url", "")));

        assertThat(ReportValidator.validate(report)).containsExactly(
                "Finding 1 (\"" + longClaim.substring(0, 60) + "...\") has no citation.",
                "Finding 2 (\"Claim.\") cites [3], which is not in the references.",
                "Reference [1] is never cited.",
                "Reference [1] has a malformed URL: \"not a url\".");
    }
}
