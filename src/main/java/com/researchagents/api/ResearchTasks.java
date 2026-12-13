package com.researchagents.api;

import com.researchagents.access.UsageLimiter;
import com.researchagents.agent.IterativeResearch;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.PipelineResult;
import com.researchagents.api.dto.RefinedResult;
import com.researchagents.api.dto.ResearchRequest;
import com.researchagents.api.dto.SearchResult;
import com.researchagents.api.dto.Usage;
import com.researchagents.config.ResearchProperties;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * The four kinds of research work, each with the most it can cost and how to read its real cost. Shared by the
 * synchronous endpoints and the jobs, so both reserve and charge the same amounts.
 */
@Component
public class ResearchTasks {

    /** A kind of research work; its name is the path after {@code /api/v1/jobs/}. */
    public enum Type {
        RESEARCH("research"), REFINE("research/refine"), PIPELINE("research/pipeline"), SEARCH("search");

        private final String path;

        Type(String path) {
            this.path = path;
        }

        public String path() {
            return path;
        }

        /** How the type is named in jobs and usage records: research, refine, pipeline or search. */
        public String kind() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * One piece of work, not started yet.
     *
     * @param reserveUsd the most it can cost (estimated USD), reserved against the caller's daily budget
     */
    public record Task<T>(Type type, double reserveUsd, Supplier<T> work, Function<T, Usage> usage) {

        /** Runs the work and charges its real cost to {@code permit}. */
        public T runAndCharge(UsageLimiter.Permit permit) {
            T result = work.get();
            permit.charge(costUsd(result));
            return result;
        }

        /** The real cost of a result (estimated USD). */
        public double costUsd(T result) {
            Usage spent = result == null ? null : usage.apply(result);
            return spent == null ? 0 : spent.estimatedCostUsd();
        }
    }

    private final ResearchCoordinator coordinator;
    private final IterativeResearch iterativeResearch;
    private final ResearchPipeline pipeline;
    private final SearchAgent searchAgent;
    private final ResearchProperties properties;

    public ResearchTasks(ResearchCoordinator coordinator, IterativeResearch iterativeResearch,
            ResearchPipeline pipeline, SearchAgent searchAgent, ResearchProperties properties) {
        this.coordinator = coordinator;
        this.iterativeResearch = iterativeResearch;
        this.pipeline = pipeline;
        this.searchAgent = searchAgent;
        this.properties = properties;
    }

    public Task<?> task(Type type, ResearchRequest request) {
        return switch (type) {
            case RESEARCH -> research(request);
            case REFINE -> refine(request);
            case PIPELINE -> pipeline(request);
            case SEARCH -> search(request);
        };
    }

    public Task<CoordinatedResult> research(ResearchRequest request) {
        String question = request.normalizedQuestion();
        return new Task<>(Type.RESEARCH, properties.coordinator().maxBudgetUsd(),
                () -> request.factCheck() == null
                        ? coordinator.research(question)
                        : coordinator.research(question, request.factCheck()),
                CoordinatedResult::totalUsage);
    }

    public Task<RefinedResult> refine(ResearchRequest request) {
        String question = request.normalizedQuestion();
        return new Task<>(Type.REFINE, properties.refinement().maxTotalUsd(),
                () -> request.factCheck() == null
                        ? iterativeResearch.research(question)
                        : iterativeResearch.research(question, request.factCheck()),
                RefinedResult::totalUsage);
    }

    public Task<PipelineResult> pipeline(ResearchRequest request) {
        String question = request.normalizedQuestion();
        return new Task<>(Type.PIPELINE, properties.coordinator().maxBudgetUsd(), () -> pipeline.run(question),
                PipelineResult::totalUsage);
    }

    public Task<SearchResult> search(ResearchRequest request) {
        String question = request.normalizedQuestion();
        return new Task<>(Type.SEARCH, properties.coordinator().maxBudgetUsd(), () -> searchAgent.search(question),
                SearchResult::usage);
    }
}
