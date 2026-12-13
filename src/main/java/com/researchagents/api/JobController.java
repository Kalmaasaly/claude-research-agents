package com.researchagents.api;

import com.researchagents.access.AccessProperties;
import com.researchagents.access.ApiKeyFilter;
import com.researchagents.api.dto.Job;
import com.researchagents.api.dto.ResearchRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Background jobs: each endpoint takes the same request as its synchronous counterpart, returns {@code 202} with
 * the job at once, and the result is read from {@code GET /api/v1/jobs/{id}}.
 */
@RestController
@RequestMapping("/api/v1/jobs")
public class JobController {

    private final JobService jobs;

    public JobController(JobService jobs) {
        this.jobs = jobs;
    }

    @PostMapping("/research")
    public ResponseEntity<Job> research(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return accepted(jobs.submit(client, ResearchTasks.Type.RESEARCH, request));
    }

    @PostMapping("/research/refine")
    public ResponseEntity<Job> refine(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return accepted(jobs.submit(client, ResearchTasks.Type.REFINE, request));
    }

    @PostMapping("/research/pipeline")
    public ResponseEntity<Job> pipeline(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return accepted(jobs.submit(client, ResearchTasks.Type.PIPELINE, request));
    }

    @PostMapping("/search")
    public ResponseEntity<Job> search(@Valid @RequestBody ResearchRequest request,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return accepted(jobs.submit(client, ResearchTasks.Type.SEARCH, request));
    }

    /** The job, with its result or error once it has finished. Another caller's job is not found. */
    @GetMapping("/{id}")
    public Job job(@PathVariable String id,
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return jobs.find(client, id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "No job " + id + ". Finished jobs are kept for jobs.retention, and none survive a restart."));
    }

    /** The caller's 50 most recent jobs, newest first, without results. */
    @GetMapping
    public List<Job> list(
            @RequestAttribute(name = ApiKeyFilter.CLIENT, required = false) AccessProperties.Client client) {
        return jobs.list(client);
    }

    private static ResponseEntity<Job> accepted(Job job) {
        return ResponseEntity.accepted().location(URI.create("/api/v1/jobs/" + job.id())).body(job);
    }
}
