package com.researchagents.api;

import com.researchagents.access.AccessProperties;
import com.researchagents.access.ApiKeyFilter;
import com.researchagents.access.UsageLimiter;
import com.researchagents.api.dto.CoordinatedResult;
import com.researchagents.api.dto.PipelineResult;
import com.researchagents.api.dto.RefinedResult;
import com.researchagents.api.dto.ResearchRequest;
import com.researchagents.api.dto.SearchResult;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Synchronous endpoints: the response is sent when the work is done, which can take minutes. For long work,
 * prefer the jobs in {@link JobController}.
 */
@RestController
@RequestMapping("/api/v1")
public class ResearchController {

    private final ResearchTasks tasks;
    private final UsageLimiter limiter;

    public ResearchController(ResearchTasks tasks, UsageLimiter limiter) {
        this.tasks = tasks;
        this.limiter = limiter;
    }

    /** Coordinated research: one pass, Claude plans the work and delegates it to the specialist agents. */
    @PostMapping("/research")
    public CoordinatedResult research(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return run(client, tasks.research(request));
    }

    /** Iterative refinement: research, evaluate, research the gaps, merge, until the report is good enough. */
    @PostMapping("/research/refine")
    public RefinedResult refine(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return run(client, tasks.refine(request));
    }

    /** Fixed pipeline: one search, then one analysis. */
    @PostMapping("/research/pipeline")
    public PipelineResult pipeline(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return run(client, tasks.pipeline(request));
    }

    /** Search only: sources and summaries, no analysis. */
    @PostMapping("/search")
    public SearchResult search(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return run(client, tasks.search(request));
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

    /** Runs {@code task} within the client's limits and charges its real cost to the client's daily budget. */
    private <T> T run(AccessProperties.Client client, ResearchTasks.Task<T> task) {
        try (UsageLimiter.Permit permit = limiter.acquire(client, task.reserveUsd())) {
            return task.runAndCharge(permit);
        }
    }
}
