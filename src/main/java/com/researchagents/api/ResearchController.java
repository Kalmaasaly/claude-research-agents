package com.researchagents.api;

import com.researchagents.access.AccessProperties;
import com.researchagents.access.ApiKeyFilter;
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
import jakarta.validation.Valid;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class ResearchController {

    private final ResearchCoordinator coordinator;
    private final IterativeResearch iterativeResearch;
    private final ResearchPipeline pipeline;
    private final SearchAgent searchAgent;
    private final UsageLimiter limiter;
    private final ResearchProperties properties;

    public ResearchController(ResearchCoordinator coordinator, IterativeResearch iterativeResearch,
            ResearchPipeline pipeline, SearchAgent searchAgent, UsageLimiter limiter, ResearchProperties properties) {
        this.coordinator = coordinator;
        this.iterativeResearch = iterativeResearch;
        this.pipeline = pipeline;
        this.searchAgent = searchAgent;
        this.limiter = limiter;
        this.properties = properties;
    }

    /** Coordinated research: one pass, Claude plans the work and delegates it to the specialist agents. */
    @PostMapping("/research")
    public CoordinatedResult research(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return limited(client, properties.coordinator().maxBudgetUsd(), CoordinatedResult::totalUsage,
                () -> request.factCheck() == null
                        ? coordinator.research(request.normalizedQuestion())
                        : coordinator.research(request.normalizedQuestion(), request.factCheck()));
    }

    /** Iterative refinement: research, evaluate, research the gaps, merge, until the report is good enough. */
    @PostMapping("/research/refine")
    public RefinedResult refine(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return limited(client, properties.refinement().maxTotalUsd(), RefinedResult::totalUsage,
                () -> request.factCheck() == null
                        ? iterativeResearch.research(request.normalizedQuestion())
                        : iterativeResearch.research(request.normalizedQuestion(), request.factCheck()));
    }

    /** Fixed pipeline: one search, then one analysis. */
    @PostMapping("/research/pipeline")
    public PipelineResult pipeline(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return limited(client, properties.coordinator().maxBudgetUsd(), PipelineResult::totalUsage,
                () -> pipeline.run(request.normalizedQuestion()));
    }

    /** Search only: sources and summaries, no analysis. */
    @PostMapping("/search")
    public SearchResult search(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return limited(client, properties.coordinator().maxBudgetUsd(), SearchResult::usage,
                () -> searchAgent.search(request.normalizedQuestion()));
    }

    /** The caller's usage today and its limits. */
    @GetMapping("/usage")
    public UsageLimiter.Snapshot usage(
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        if (client == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Usage is tracked only when access is enabled.");
        }
        return limiter.usage(client);
    }

    /** Runs {@code work} within the client's limits and charges its real cost to the client's daily budget. */
    private <T> T limited(AccessProperties.Client client, double reserveUsd, Function<T, Usage> usage,
            Supplier<T> work) {
        try (UsageLimiter.Permit permit = limiter.acquire(client, reserveUsd)) {
            T result = work.get();
            Usage spent = result == null ? null : usage.apply(result);
            permit.charge(spent == null ? 0 : spent.estimatedCostUsd());
            return result;
        }
    }
}
