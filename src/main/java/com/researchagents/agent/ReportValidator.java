package com.researchagents.agent;

import com.researchagents.api.dto.ResearchReport;
import com.researchagents.api.dto.ResearchReport.Conflict;
import com.researchagents.api.dto.ResearchReport.Finding;
import com.researchagents.api.dto.ResearchReport.Reference;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Proofreads the citations of a structured report. Plain code, no model: it checks the
 * structure of every citation, not whether a source really says what the claim says.
 *
 * <ol>
 *   <li>the report has at least one finding;</li>
 *   <li>every finding has at least one citation;</li>
 *   <li>every citation number resolves to a reference;</li>
 *   <li>every reference is cited at least once;</li>
 *   <li>every reference URL is well formed ({@code http} or {@code https} with a host);</li>
 *   <li>no duplicates: each reference number and each source URL appears only once.</li>
 * </ol>
 */
public final class ReportValidator {

    private static final int EXCERPT_LENGTH = 60;

    private ReportValidator() {
    }

    /** @return the problems found, in a form the report agent can act on; empty if the report passed */
    public static List<String> validate(ResearchReport report) {
        List<String> problems = new ArrayList<>();
        Set<Integer> referenceNumbers = new TreeSet<>();
        for (Reference reference : report.references()) {
            referenceNumbers.add(reference.number());
        }
        Set<Integer> cited = new TreeSet<>();

        // 1. A report with no findings is not a report.
        if (report.findings().isEmpty()) {
            problems.add("The report has no findings.");
        }

        // 2 and 3. Every finding is cited, and every citation points to a reference.
        for (int i = 0; i < report.findings().size(); i++) {
            Finding finding = report.findings().get(i);
            String where = "Finding " + (i + 1) + " (\"" + excerpt(finding.claim()) + "\")";
            if (finding.citations().isEmpty()) {
                problems.add(where + " has no citation.");
            }
            checkCitations(where, finding.citations(), referenceNumbers, cited, problems);
        }
        for (int i = 0; i < report.conflictingEvidence().size(); i++) {
            Conflict conflict = report.conflictingEvidence().get(i);
            String where = "Conflict " + (i + 1) + " (\"" + excerpt(conflict.topic()) + "\")";
            checkCitations(where, conflict.citations(), referenceNumbers, cited, problems);
        }

        // 4. Every reference is used.
        for (Integer number : referenceNumbers) {
            if (!cited.contains(number)) {
                problems.add("Reference [" + number + "] is never cited.");
            }
        }

        // 5. URLs are at least well formed.
        for (Reference reference : report.references()) {
            if (!isWellFormedUrl(reference.url())) {
                problems.add("Reference [" + reference.number() + "] has a malformed URL: \""
                        + (reference.url() == null ? "" : reference.url()) + "\".");
            }
        }

        // 6. No duplicates: each number and each source appears once in the references.
        Map<Integer, Integer> numberCounts = new TreeMap<>();
        Map<String, Integer> firstByUrl = new HashMap<>();
        for (Reference reference : report.references()) {
            numberCounts.merge(reference.number(), 1, Integer::sum);
            String key = normalizeUrl(reference.url());
            if (key.isEmpty()) {
                continue;
            }
            Integer first = firstByUrl.putIfAbsent(key, reference.number());
            if (first != null) {
                problems.add("Reference [" + reference.number() + "] has the same URL as reference ["
                        + first + "]; merge them into one reference.");
            }
        }
        numberCounts.forEach((number, count) -> {
            if (count > 1) {
                problems.add("Reference number [" + number + "] is used by " + count
                        + " references; each reference needs its own number.");
            }
        });
        return List.copyOf(problems);
    }

    /** Same source despite case, a trailing slash or a "www." prefix. */
    static String normalizeUrl(String url) {
        if (url == null) {
            return "";
        }
        String key = url.strip().toLowerCase(Locale.ROOT)
                .replaceFirst("^https?://", "")
                .replaceFirst("^www\\.", "");
        while (key.endsWith("/")) {
            key = key.substring(0, key.length() - 1);
        }
        return key;
    }

    private static void checkCitations(String where, List<Integer> citations, Set<Integer> referenceNumbers,
            Set<Integer> cited, List<String> problems) {
        for (Integer number : citations) {
            if (number == null || !referenceNumbers.contains(number)) {
                problems.add(where + " cites [" + number + "], which is not in the references.");
            } else {
                cited.add(number);
            }
        }
    }

    static boolean isWellFormedUrl(String url) {
        if (url == null || url.isBlank() || !url.equals(url.strip())) {
            return false;
        }
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null && !uri.getHost().isBlank();
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static String excerpt(String text) {
        if (text == null) {
            return "";
        }
        String stripped = text.strip();
        return stripped.length() <= EXCERPT_LENGTH ? stripped : stripped.substring(0, EXCERPT_LENGTH) + "...";
    }
}
