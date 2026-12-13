package com.researchagents.api;

import com.researchagents.agent.IterativeResearch;
import com.researchagents.agent.ResearchCoordinator;
import com.researchagents.agent.ResearchPipeline;
import com.researchagents.agent.SearchAgent;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.PipelineResult;
import com.researchagents.api.dto.RefinedResult;
import com.researchagents.api.dto.ResearchRequest;
import com.researchagents.api.dto.SearchResult;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ResearchController {

    private final ResearchCoordinator coordinator;
    private final IterativeResearch iterativeResearch;
    private final ResearchPipeline pipeline;
    private final SearchAgent searchAgent;

    public ResearchController(ResearchCoordinator coordinator, IterativeResearch iterativeResearch,
            ResearchPipeline pipeline, SearchAgent searchAgent) {
        this.coordinator = coordinator;
        this.iterativeResearch = iterativeResearch;
        this.pipeline = pipeline;
        this.searchAgent = searchAgent;
    }

    /** Coordinated research: one pass, Claude plans the work and delegates it to the specialist agents. */
    @PostMapping("/research")
    public CoordinatedResult research(@Valid @RequestBody ResearchRequest request) {
        return request.factCheck() == null
                ? coordinator.research(request.normalizedQuestion())
                : coordinator.research(request.normalizedQuestion(), request.factCheck());
    }

    /** Iterative refinement: research, evaluate, research the gaps, merge, until the report is good enough. */
    @PostMapping("/research/refine")
    public RefinedResult refine(@Valid @RequestBody ResearchRequest request) {
        return request.factCheck() == null
                ? iterativeResearch.research(request.normalizedQuestion())
                : iterativeResearch.research(request.normalizedQuestion(), request.factCheck());
    }

    /** Fixed pipeline: one search, then one analysis. */
    @PostMapping("/research/pipeline")
    public PipelineResult pipeline(@Valid @RequestBody ResearchRequest request) {
        return pipeline.run(request.normalizedQuestion());
    }

    /** Search only: sources and summaries, no analysis. */
    @PostMapping("/search")
    public SearchResult search(@Valid @RequestBody ResearchRequest request) {
        return searchAgent.search(request.normalizedQuestion());
    }
}
