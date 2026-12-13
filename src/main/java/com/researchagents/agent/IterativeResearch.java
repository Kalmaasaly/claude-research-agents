package com.researchagents.agent;

import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.Evaluation;
import com.researchagents.api.dto.RefinedResult;
import com.researchagents.api.dto.ResearchPass;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Iterative refinement: instead of rerunning everything when a report is weak, fix only what is weak.
 *
 * <ol>
 *   <li>The coordinator runs a research pass and the report agent writes a report.</li>
 *   <li>The {@link EvaluatorAgent}, which did none of the work, grades it and turns its fillable gaps
 *       into follow-up queries.</li>
 *   <li>If it falls short, a refinement pass researches only those queries, and the synthesis agent
 *       merges the new findings with the previous report.</li>
 *   <li>Repeat until a stop condition: the criteria are met, the evaluator has nothing left to search,
 *       the pass limit is reached, or another pass would not fit in the total budget. If a refinement
 *       pass fails (an API error, for example), the run stops there and keeps the earlier passes.</li>
 * </ol>
 * The report with the best score is returned, so a weaker refinement cannot make the answer worse.
 */
@Service
public class IterativeResearch {

    private static final Logger log = LoggerFactory.getLogger(IterativeResearch.class);

    static final String MEETS_CRITERIA = "meets_criteria";
    static final String NO_FOLLOW_UP_QUERIES = "no_follow_up_queries";
    static final String MAX_PASSES = "max_passes";
    static final String BUDGET = "budget";
    static final String NO_REPORT = "no_report";
    static final String EVALUATION_FAILED = "evaluation_failed";
    static final String REFINEMENT_FAILED = "refinement_failed";

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final ResearchCoordinator coordinator;
    private final EvaluatorAgent evaluator;
    private final ResearchProperties.Refinement settings;
    private final double passBudgetUsd;
    private final boolean factCheckByDefault;

    public IterativeResearch(ResearchCoordinator coordinator, EvaluatorAgent evaluator,
            ResearchProperties properties) {
        this.coordinator = coordinator;
        this.evaluator = evaluator;
        this.settings = properties.refinement();
        this.passBudgetUsd = properties.coordinator().maxBudgetUsd();
        this.factCheckByDefault = properties.factCheck().enabled();
    }

    public RefinedResult research(String question) {
        return research(question, factCheckByDefault);
    }

    public RefinedResult research(String question, boolean factCheck) {
        long started = System.currentTimeMillis();
        List<ResearchPass> passes = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        Usage total = Usage.NONE;
        List<String> queries = List.of();
        int number = 1;
        String stopReason;

        log.info("Pass 1: initial research");
        CoordinatedResult run = coordinator.research(question, factCheck, null);
        while (true) {
            total = total.plus(run.totalUsage());
            evidence.addAll(run.searchEvidence());
            log.info("Pass {} finished: {} delegations, stop reason {}, cost ${}", number, run.delegations().size(),
                    run.stopReason(), money(run.totalUsage().estimatedCostUsd()));

            if (run.structured() == null) {
                passes.add(new ResearchPass(number, queries, run, null));
                stopReason = NO_REPORT;
                break;
            }
            if (total.estimatedCostUsd() >= settings.maxTotalUsd()) {
                passes.add(new ResearchPass(number, queries, run, null));
                stopReason = BUDGET;
                break;
            }

            Evaluation evaluation;
            try {
                evaluation = evaluator.evaluate(question, run.structured());
            } catch (RuntimeException e) {
                log.warn("The evaluation of pass {} failed: {}", number, e.getMessage());
                passes.add(new ResearchPass(number, queries, run, null));
                stopReason = EVALUATION_FAILED;
                break;
            }
            total = total.plus(evaluation.usage());
            passes.add(new ResearchPass(number, queries, run, evaluation));
            log.info("Pass {} evaluation: score {}/10, meets criteria {}. {}", number, evaluation.score(),
                    evaluation.meetsCriteria(), evaluation.assessment());

            // Stop conditions, in order.
            if (evaluation.meetsCriteria()) {
                stopReason = MEETS_CRITERIA;
                break;
            }
            if (evaluation.followUpQueries().isEmpty()) {
                stopReason = NO_FOLLOW_UP_QUERIES;
                break;
            }
            if (number >= settings.maxPasses()) {
                stopReason = MAX_PASSES;
                break;
            }
            if (total.estimatedCostUsd() + passBudgetUsd > settings.maxTotalUsd()) {
                log.info("Spent ${}; another pass (up to ${}) would pass the total budget of ${}",
                        money(total.estimatedCostUsd()), money(passBudgetUsd), money(settings.maxTotalUsd()));
                stopReason = BUDGET;
                break;
            }

            queries = evaluation.followUpQueries();
            number++;
            log.info("Pass {}: refinement with {} follow-up queries: {}", number, queries.size(), queries);
            try {
                run = coordinator.research(question, factCheck,
                        new ResearchCoordinator.Refinement(number, queries, run.structured(), evidence));
            } catch (RuntimeException e) {
                // A report from an earlier pass exists: return it instead of losing every finished pass.
                log.warn("Refinement pass {} failed; keeping the reports of the earlier passes: {}", number,
                        e.getMessage());
                stopReason = REFINEMENT_FAILED;
                break;
            }
        }

        ResearchPass best = best(passes);
        List<Integer> scores = passes.stream()
                .filter(p -> p.evaluation() != null)
                .map(p -> p.evaluation().score())
                .toList();
        String savedTo = best.run().structured() == null ? null : save(best.run().answer());
        log.info("Refinement stopped ({}) after {} pass(es); scores {}; returning pass {}; total cost ${}",
                stopReason, passes.size(), scores, best.number(), money(total.estimatedCostUsd()));

        return new RefinedResult(best.run().answer(), stopReason, best.number(), scores, passes, total,
                System.currentTimeMillis() - started, savedTo);
    }

    /** The evaluated pass with the highest score (the latest on a tie); else the latest pass with a report. */
    static ResearchPass best(List<ResearchPass> passes) {
        Comparator<ResearchPass> byScoreThenNumber = Comparator
                .comparingInt((ResearchPass p) -> p.evaluation().score())
                .thenComparingInt(ResearchPass::number);
        return passes.stream()
                .filter(p -> p.evaluation() != null)
                .max(byScoreThenNumber)
                .or(() -> passes.stream()
                        .filter(p -> p.run().structured() != null)
                        .max(Comparator.comparingInt(ResearchPass::number)))
                .orElse(passes.get(0));
    }

    /** Saves the report as Markdown; returns its path, or {@code null} if saving is off or failed. */
    private String save(String markdown) {
        if (settings.outputDir() == null || settings.outputDir().isBlank()) {
            return null;
        }
        try {
            Path dir = Path.of(settings.outputDir());
            Files.createDirectories(dir);
            Path file = dir.resolve("report-" + LocalDateTime.now().format(FILE_TIME) + ".md");
            Files.writeString(file, markdown + "\n", StandardCharsets.UTF_8);
            log.info("Report saved to {}", file.toAbsolutePath());
            return file.toAbsolutePath().toString();
        } catch (IOException | RuntimeException e) {
            log.warn("Could not save the report to {}: {}", settings.outputDir(), e.getMessage());
            return null;
        }
    }

    private static String money(double usd) {
        return String.format(Locale.ROOT, "%.2f", usd);
    }
}
