package com.researchagents.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.researchagents.api.dto.AnalysisResult;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Source;
import com.researchagents.api.dto.Usage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Calls the real Claude API once (no web search). Run with:
 * <pre>mvn test -Dlive=true</pre>
 * with ANTHROPIC_API_KEY set.
 *
 * <p>The analysis agent gets a fixed set of fictional sources containing a planted agreement,
 * a planted contradiction and a planted gap, and must find all three without inventing sources.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfSystemProperty(named = "live", matches = "true")
@EnabledIfEnvironmentVariable(named = "ANTHROPIC_API_KEY", matches = ".+")
class AnalysisAgentLiveTest {

    private static final List<Source> SOURCES = List.of(
            new Source("Fabrikam Passkey Index 2026", "https://fabrikam.example/passkey-index-2026"),
            new Source("Tailspin Security Blog: Passkeys one year on", "https://tailspin.example/blog/passkeys"),
            new Source("Litware Consumer Login Report", "https://litware.example/login-report"),
            new Source("Northwind Consumer Survey", "https://northwind.example/survey-2026"),
            new Source("Contoso Sign-in Preference Index", "https://contoso.example/preference-index"));

    private static final String REPORT = """
            1. Fabrikam Passkey Index 2026 - 38% of consumer sign-ins at 15 large websites now use a passkey, \
            up from 24% a year earlier. Adoption is growing fastest on mobile.
            2. Tailspin Security Blog - passkey sign-ins grew steadily across consumer apps this year. \
            The author notes account recovery is still a weak point when a phone is lost.
            3. Litware Consumer Login Report - the share of consumers who created at least one passkey \
            rose from 31% to 52% in twelve months.
            4. Northwind Consumer Survey - 70% of consumers say they still PREFER passwords, because \
            passkeys feel confusing and they do not know where the passkey is stored.
            5. Contoso Sign-in Preference Index - 64% of consumers say they PREFER passkeys over \
            passwords, because sign-in is faster and there is nothing to remember.""";

    private AnthropicClient client;
    private AnalysisResult result;

    @BeforeAll
    void analyzeOnce() {
        client = AnthropicOkHttpClient.fromEnv();
        AnalysisAgent agent = new AnalysisAgent(client, TestFixtures.requests(), TestFixtures.costs(),
                new ObjectMapper());
        SearchResult search = new SearchResult(REPORT, List.of(), SOURCES, "end_turn", 1, Usage.NONE);

        result = agent.analyze("The adoption of passkeys as a password replacement", search);
        System.out.printf("%n%s%n%n(stop reason %s, estimated cost $%.4f)%n",
                result.findings(), result.stopReason(), result.usage().estimatedCostUsd());
    }

    @AfterAll
    void close() {
        if (client != null) {
            client.close();
        }
    }

    private String findings() {
        return result.findings().toLowerCase(Locale.ROOT);
    }

    @Test
    @DisplayName("finds the claim shared by several sources")
    void findsAgreement() {
        assertThat(findings()).containsAnyOf("grow", "increas", "rising", "rose", "up from");
    }

    @Test
    @DisplayName("finds the contradiction between Northwind and Contoso")
    void findsContradiction() {
        assertThat(result.findings()).contains("Northwind").contains("Contoso");
        assertThat(findings()).containsAnyOf("disagree", "conflict", "contradict", "tension", "inconsistent",
                "differ");
    }

    @Test
    @DisplayName("finds the gap: no source covers organizations")
    void findsGap() {
        assertThat(findings()).containsAnyOf("enterprise", "workforce", "business", "employee", "organization",
                "organisation", "compan", "cost");
    }

    @Test
    @DisplayName("cites no source it was not given")
    void staysGrounded() {
        Set<String> given = SOURCES.stream().map(Source::url).collect(Collectors.toSet());
        Matcher urls = Pattern.compile("https?://[^\\s)\\]>\"']+").matcher(result.findings());
        while (urls.find()) {
            String url = urls.group().replaceAll("[.,;:]+$", "");
            assertThat(given).as("unexpected URL %s", url).contains(url);
        }
    }

    @Test
    @DisplayName("finishes normally")
    void finishesNormally() {
        assertThat(result.stopReason()).isEqualTo("end_turn");
    }
}
