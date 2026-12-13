# Claude Research Agents

[![CI](https://github.com/Kalmaasaly/claude-research-agents/actions/workflows/ci.yml/badge.svg)](https://github.com/Kalmaasaly/claude-research-agents/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-green)
![License: MIT](https://img.shields.io/badge/License-MIT-yellow)

A Spring Boot service that answers research questions with a team of Claude agents.
A **coordinator** agent splits a question into subtasks and delegates them to a **search** agent
(live web search), an **analysis** agent (one per topic: claims with their source URLs, disagreements and gaps),
a **synthesis** agent (combines all analyses, resolves conflicts and rates its confidence),
a **report** agent (writes a Markdown research report with numbered citations, references and open gaps)
and a **fact-check** agent (checks every cited claim against what its source says; the report agent fixes
what does not match). The response contains that report, unchanged, with a full trace of who did what and
what it cost.

On top of that, **iterative refinement** (`/research/refine`) lets the system improve its own work: a
standalone **evaluator** agent grades the report, turns its fillable gaps into follow-up queries, and a
refinement pass researches only those gaps and merges them into the report. It repeats until the report
meets the criteria, within a total budget it cannot exceed.

The same agents are also exposed as a fixed **pipeline** and as plain **search**, so the three
orchestration strategies can be compared on the same question.

## How it works

```mermaid
flowchart LR
    Q([Question]) --> C
    subgraph Coordinator["Coordinator agent (Claude)"]
        C[Plan, delegate, assemble]
    end
    C -- "search_agent(topic)" --> S1[Search agent<br/>web search]
    C -- "search_agent(topic)" --> S2[Search agent<br/>web search]
    S1 -- "summary + search_id" --> C
    S2 -- "summary + search_id" --> C
    C -- "analysis_agent(search_id 1)" --> A1[Analysis agent<br/>no tools]
    C -- "analysis_agent(search_id 2)" --> A2[Analysis agent<br/>no tools]
    S1 -. "full results (Java)" .-> A1
    S2 -. "full results (Java)" .-> A2
    A1 -- "summary + analysis_id" --> C
    A2 -- "summary + analysis_id" --> C
    C -- "synthesis_agent(analysis_ids)" --> Y[Synthesis agent<br/>no tools, runs once]
    A1 -. "full analyses (Java)" .-> Y
    A2 -. "full analyses (Java)" .-> Y
    Y -- "done" --> C
    C -- "report_agent(title)" --> W[Report agent<br/>no tools, runs once]
    Y -. "full synthesis (Java)" .-> W
    W -. "report JSON (Java)" .-> V[Citation check<br/>plain Java]
    V -. "problems, once" .-> W
    V -. "Markdown report + validation" .-> R([Cited report + delegation trace])
```

1. The coordinator model receives the question and four tools, `search_agent`, `analysis_agent`,
   `synthesis_agent` and `report_agent`.
   It has **no web search of its own**, so it can only plan and delegate.
2. Searches requested in the same turn run **in parallel** on virtual threads.
3. Each search returns only a short summary (`search_id`, titles, URLs) to the coordinator.
   The **full results stay in the service** and are passed to the analysis agent unchanged, selected by
   `search_id`, so nothing is lost or paraphrased between agents and the coordinator's context stays small.
4. The analysis agent runs **once per topic** and has **no tools**: every finding must come from the
   sources it was given. It tags each claim with the title and URL of its sources and reports disagreements
   without resolving them. It is told to be complete but compact, and the coordinator receives only a short
   summary of each analysis (`analysis_id`, focus, number of sources cited): the full text stays in the service.
5. The synthesis agent runs **exactly once**, on all analyses (passed in full, selected by `analysis_id`).
   It resolves conflicts (corroborated, newer and primary sources win; competing numbers are never averaged),
   gives each conclusion a confidence level, keeps every open gap and preserves the source URLs.
6. The report agent runs **exactly once**, after the synthesis (passed in full). It returns the report as
   **JSON with a fixed schema** (structured output): executive summary, findings with citation numbers,
   conflicting evidence, confidence and limitations, and numbered references. It may cite only sources from
   the synthesis and must never invent a URL. The service renders the JSON as Markdown.
7. **The citations are checked in code** (`ReportValidator`, no model): the report has findings, every finding
   is cited, every citation resolves to a reference, every reference is cited, every URL is well formed and no
   source or number appears twice. A report with problems is sent back to the report agent **once** with the
   list of problems; the better of the two versions is kept. The result is returned as `validation`.
8. The **fact-check agent** (no tools) runs once per pass, right after the report. It compares every
   (finding, citation) pair with the search agent's summary of that source: `supported`, `contradicted`,
   `overstated`, `wrong_source` or `unverifiable` (a summary is shorter than its source, so missing detail
   is never counted as an error). Flagged claims go back to the report agent once, which rewrites, recites or
   removes them; the corrected report is kept only if its citations are no worse. The result is `factCheck`.
9. The pass **ends as soon as the report is written and fact-checked**, and the report is returned as written
   and checked (`stopReason: report_completed`). Whenever a report exists it is the answer, however the run
   ended, so the coordinator never gets the chance to rewrite or summarize it.
   The loop is bounded by configurable limits on turns, searches, analyses and **cost**: once the estimated
   cost passes `max-budget-usd`, no new delegation starts and the run ends with `stopReason: budget_exceeded`.
   Requests over a limit are rejected with a message the coordinator can act on.

```mermaid
sequenceDiagram
    participant U as Client
    participant C as Coordinator
    participant S as Search agent
    participant A as Analysis agent
    participant Y as Synthesis agent
    participant W as Report agent
    U->>C: Compare solid-state and sodium-ion batteries
    par in parallel
        C->>S: search_agent("solid-state batteries")
        C->>S: search_agent("sodium-ion batteries")
    end
    S-->>C: search_id 1, sources
    S-->>C: search_id 2, sources
    par in parallel
        C->>A: analysis_agent(search_ids [1])
        C->>A: analysis_agent(search_ids [2])
    end
    A-->>C: analysis_id 1: claims, disagreements, gaps
    A-->>C: analysis_id 2: claims, disagreements, gaps
    C->>Y: synthesis_agent(analysis_ids [1, 2])
    Y-->>C: synthesis complete (full text kept in the service)
    C->>W: report_agent("Solid-state vs sodium-ion batteries")
    W-->>U: cited Markdown report, unchanged + delegations + cost
```

### Iterative refinement

`POST /api/v1/research/refine` wraps the coordinator in an evaluate-and-refine loop:

```mermaid
flowchart LR
    P1[Pass 1<br/>full research] --> E{Evaluator<br/>score 1-10}
    E -- "meets criteria" --> R([Best report<br/>+ reports/*.md])
    E -- "fillable gaps:<br/>up to 3 follow-up queries" --> P2[Refinement pass<br/>search only the gaps]
    P2 -- "synthesis merges new analyses<br/>with the previous report" --> E
```

- The **evaluator** is not one of the coordinator's agents: no tools, its own call, a fresh context every
  time. The agents that did the work never grade it. It scores coverage, source diversity, recency (it is
  given today's date) and gaps, and writes a focused query for each gap research can fill. Inherent
  limitations ("no long-term studies exist yet") get no query. The rules are enforced in code too: a report
  meets the criteria only with a score of at least `min-score`.
- The report schema has an **`open_gaps`** field: each gap, carried from the analysis through the synthesis,
  becomes a short, searchable phrase, the evaluator's work order.
- On a refinement pass the coordinator receives only the follow-up queries; the previous report stays in
  the service and reaches the synthesis agent automatically, which merges old and new findings and removes
  the gaps that were filled. The fact-check sees the search evidence of **every** pass, so merged claims
  from earlier passes are verified too.
- **Stop conditions**, in order: `meets_criteria`, `no_follow_up_queries`, `max_passes`, `budget` (a new
  pass starts only if the spending so far plus one full pass budget fits in `max-total-usd`), plus
  `no_report`, `evaluation_failed` and `refinement_failed` (a refinement pass failed, for example on an API
  error; the passes already finished are kept, so the request still returns the best report instead of an
  error). The returned report is the **best-scoring** pass, so a weaker
  refinement cannot make the answer worse. It is also saved to `reports/report-<time>.md`.

## API

Every request needs an API key (see [API keys and limits](#api-keys-and-limits)), sent as
`Authorization: Bearer <key>` or `X-API-Key: <key>`.
The research endpoints accept `POST` with `{"question": "..."}` (1-2000 characters) and return JSON.
`/research` and `/research/refine` also accept `"factCheck": true|false` to override
`research.fact-check.enabled`, so the same question can be compared with and without the fact-check agent.
Errors use [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details.

| Endpoint | Strategy | Who decides the steps |
|---|---|---|
| `POST /api/v1/research` | One pass: coordinator delegates to search, analysis, synthesis, report and fact-check agents | Claude |
| `POST /api/v1/research/refine` | Passes until the evaluator is satisfied: returns the best report, every pass and its score | Claude + evaluator |
| `POST /api/v1/research/pipeline` | One search, then one analysis | Fixed |
| `POST /api/v1/search` | Search only: sources and summaries | Fixed |
| `GET /api/v1/usage` | The caller's spending today and its limits | - |

### Background jobs

A coordinated run takes one to several minutes and a refined run longer, which is more than many proxies,
load balancers and clients wait for. Each research endpoint therefore also exists as a **job**: same path
under `/api/v1/jobs`, same request body, but the response is `202 Accepted` at once, with the job and a
`Location` header. Poll the job until its `status` is `SUCCEEDED` or `FAILED`.

| Endpoint | Meaning |
|---|---|
| `POST /api/v1/jobs/research` | Queue a coordinated research run |
| `POST /api/v1/jobs/research/refine` | Queue an iterative refinement |
| `POST /api/v1/jobs/research/pipeline` | Queue a pipeline run |
| `POST /api/v1/jobs/search` | Queue a search |
| `GET /api/v1/jobs/{id}` | The job; once finished, its `result` (the body the synchronous endpoint returns) or its `error` |
| `GET /api/v1/jobs` | The caller's 50 most recent jobs, newest first, without results |

```bash
curl -i -X POST http://localhost:8080/api/v1/jobs/research/refine \
  -H "Authorization: Bearer $RESEARCH_API_KEY" -H "Content-Type: application/json" \
  -d '{"question": "Compare solid-state and sodium-ion batteries for electric vehicles."}'
# HTTP/1.1 202
# Location: /api/v1/jobs/7d9868e9-df60-453e-bd68-bd34c6fa2fe1
# {"id":"7d9868e9-...","type":"refine","status":"QUEUED","question":"Compare ...","createdAt":"..."}

curl http://localhost:8080/api/v1/jobs/7d9868e9-df60-453e-bd68-bd34c6fa2fe1 \
  -H "Authorization: Bearer $RESEARCH_API_KEY"
# {"id":"7d9868e9-...","status":"SUCCEEDED","estimatedCostUsd":0.88,"result":{"answer":"# ...", ...}, ...}
```

`status` goes `QUEUED` → `RUNNING` → `SUCCEEDED` or `FAILED`. A failed job's `error` is the problem the
synchronous endpoint would have returned (for example `502` when the agents found nothing); the `GET`
itself still returns `200`. A job belongs to the API key that created it: another key gets `404`.

The caller's limits apply when the job is **submitted**: an over-limit job is refused with `429` and never
queued. Queued and running jobs both count toward `max-concurrent` and reserve their cost against the daily
budget until they finish. When every worker is busy and the queue is full, a new job gets `503` with
`Retry-After`.

Jobs are kept in memory: a restart loses queued, running and finished jobs, and a finished job can be
read for `jobs.retention` (24 hours).

### Example

```bash
curl -X POST http://localhost:8080/api/v1/research \
  -H "Authorization: Bearer $RESEARCH_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"question": "Compare solid-state and sodium-ion batteries for electric vehicles. Cover cost, safety and range."}'
```

Response (shortened):

```json
{
  "answer": "# Solid-state vs Sodium-ion Batteries for EVs\n\n## Executive Summary\n... [1, 3] ...\n\n## References\n\n[1] ...",
  "stopReason": "report_completed",
  "validation": { "passed": true, "retried": false, "problems": [], "initialProblems": [] },
  "coordinatorTurns": 4,
  "delegations": [
    { "step": 1, "agent": "search_agent", "task": "solid-state batteries for EVs: cost, safety, range",
      "status": "COMPLETED", "searchId": 1, "sourcesFound": 7, "durationMs": 48210, "costUsd": 0.21 },
    { "step": 2, "agent": "search_agent", "task": "sodium-ion batteries for EVs: cost, safety, range",
      "status": "COMPLETED", "searchId": 2, "sourcesFound": 6, "durationMs": 45903, "costUsd": 0.19 },
    { "step": 3, "agent": "analysis_agent", "task": "solid-state: cost, safety and range",
      "status": "COMPLETED", "durationMs": 31877, "costUsd": 0.05 },
    { "step": 4, "agent": "analysis_agent", "task": "sodium-ion: cost, safety and range",
      "status": "COMPLETED", "durationMs": 29410, "costUsd": 0.05 },
    { "step": 5, "agent": "synthesis_agent", "task": "Synthesize analyses [1, 2]",
      "status": "COMPLETED", "durationMs": 35120, "costUsd": 0.06 },
    { "step": 6, "agent": "report_agent", "task": "Write report: Solid-state vs sodium-ion batteries",
      "status": "COMPLETED", "durationMs": 38950, "costUsd": 0.04 }
  ],
  "coordinatorUsage": { "inputTokens": 6120, "outputTokens": 1840, "webSearches": 0, "estimatedCostUsd": 0.0613 },
  "totalUsage": { "inputTokens": 61480, "outputTokens": 9230, "webSearches": 18, "estimatedCostUsd": 0.5106 },
  "durationMs": 96512
}
```

Values are illustrative; answers, sources and costs vary between runs. Cost figures are estimates
computed from the prices in `application.yml`.

`stopReason` is `report_completed` for a finished report. Anything else (`end_turn`, `max_turns`,
`budget_exceeded`) means the run ended without a report and `validation` is `null`, even though the HTTP
status is 200. `validation.initialProblems` lists what the first version of the report got wrong when
`retried` is `true`.

`/research/refine` returns `answer` (the best report), `stopReason`, `bestPass`, `scores` (one per evaluated
pass, for example `[7, 9]`), `passes` (each with its `followUpQueries`, the full coordinator `run` and its
`evaluation`), `totalUsage` and `savedTo`.

A request without a valid key gets `401`. A request over one of the caller's limits gets `429` with a
`Retry-After` header (seconds) when waiting will help.

## API keys and limits

Each caller (client) has its own API key and its own limits. The service stores only the SHA-256 hash of
a key, never the key itself, and does not start when no client is configured.

| Limit | Default | Meaning |
|---|---|---|
| `requests-per-minute` | `10` | Requests accepted in any 60 seconds |
| `max-concurrent` | `2` | Requests running at the same time |
| `daily-budget-usd` | `5.00` | Estimated spending per UTC day |

Before a request starts, the most it can cost is reserved against the daily budget:
`research.coordinator.max-budget-usd` for `/research`, `/research/pipeline` and `/search`, and
`research.refinement.max-total-usd` for `/research/refine`. When the request ends, the reservation is
replaced by its real cost (`totalUsage.estimatedCostUsd`), so requests running in parallel cannot pass the
budget together. A run can still go slightly over its own ceiling (work already running in parallel
finishes), so the daily budget can be passed by that much. A request that fails with an error is not
charged. A daily budget lower than `max-total-usd` means that client cannot use `/research/refine`.

Usage is kept in memory: it resets when the service restarts and is not shared between instances.

**Create a key** for a new client, give the key to the client, and configure only its hash:

```bash
KEY="ra_$(openssl rand -hex 24)"; echo "$KEY"   # give this to the client, then forget it
printf %s "$KEY" | sha256sum                    # the hash to configure
```

PowerShell:

```powershell
$b = [byte[]]::new(24); [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
$key = "ra_" + -join ($b | % { "{0:x2}" -f $_ }); $key
-join ([Security.Cryptography.SHA256]::Create().ComputeHash([Text.Encoding]::UTF8.GetBytes($key)) | % { "{0:x2}" -f $_ })
```

**Configure the clients** outside the source tree, in a file passed with
`--spring.config.additional-location=file:/etc/research/clients.yml`:

```yaml
access:
  clients:
    - id: acme
      key-sha256: <hash>
      daily-budget-usd: 10.00
    - id: beta-tester
      key-sha256: <hash>
      requests-per-minute: 2
      max-concurrent: 1
      daily-budget-usd: 1.00
```

or with environment variables, for example `ACCESS_CLIENTS_0_ID=acme` and `ACCESS_CLIENTS_0_KEY_SHA256=<hash>`.
To revoke a key, remove its client and restart the service.

For local development only, `ACCESS_ENABLED=false` turns keys and limits off.

## Getting started

Requirements: Java 21, Maven 3.9+, an [Anthropic API key](https://console.anthropic.com/).

```bash
export ANTHROPIC_API_KEY=sk-ant-...      # PowerShell: $env:ANTHROPIC_API_KEY="sk-ant-..."
export ACCESS_ENABLED=false             # local development only: no API keys or limits
mvn spring-boot:run
```

The service starts on `http://localhost:8080`.

### Docker

```bash
docker build -t claude-research-agents .
docker run -p 8080:8080 -e ANTHROPIC_API_KEY \
  -e ACCESS_CLIENTS_0_ID=acme -e ACCESS_CLIENTS_0_KEY_SHA256=<hash> claude-research-agents
```

## Configuration

`src/main/resources/application.yml` (any value can be overridden with an environment variable,
for example `RESEARCH_COORDINATOR_MAX_SEARCH_DELEGATIONS=6`):

| Property | Default | Meaning |
|---|---|---|
| `research.model` | `claude-haiku-4-5-20251001` | Model used by every agent |
| `research.max-tokens` | `16000` | Output token limit per model call |
| `research.search.max-web-searches` | `10` | Web searches per search task |
| `research.search.max-continuations` | `5` | Resumes of a paused server-side turn |
| `research.search.web-search-enabled` | `true` | Gives the search agent its web search tool; `false` only to test failure handling |
| `research.coordinator.max-turns` | `14` | Coordinator model calls per request |
| `research.coordinator.max-search-delegations` | `4` | Search tasks per request |
| `research.coordinator.max-analysis-delegations` | `4` | Analysis tasks per request (one per topic) |
| `research.coordinator.max-budget-usd` | `1.00` | Estimated cost ceiling per request; checked between turns, so work already running in parallel can pass it |
| `research.fact-check.enabled` | `true` | Registers `fact_check_agent`; a request can override it with `factCheck` |
| `research.refinement.max-passes` | `3` | Research passes per refined request, the initial pass included |
| `research.refinement.min-score` | `8` | Evaluator score a report needs to meet the criteria |
| `research.refinement.max-follow-up-queries` | `3` | Follow-up searches per refinement pass |
| `research.refinement.max-total-usd` | `3.50` | Ceiling of a whole refined run; a pass starts only if spent + `max-budget-usd` fits |
| `research.refinement.output-dir` | `reports` | Where the final report is saved as Markdown; blank to not save |
| `research.pricing.*` | Haiku 4.5 list prices | Used only for cost estimates |
| `access.enabled` | `true` | Requires an API key and applies the per-client limits; `false` for local development only |
| `access.clients[n].*` | none | Callers and their limits, see [API keys and limits](#api-keys-and-limits) |
| `jobs.workers` | `4` | Jobs running at the same time, across all clients |
| `jobs.queue-capacity` | `100` | Jobs waiting for a worker; past it a new job gets `503` |
| `jobs.retention` | `24h` | How long a finished job and its result can be read |

The synthesis, report and fact-check agents run at most once per research pass.

Requests use the API's server-side fallback, so a request declined by a safety classifier is retried
on a fallback model within the same call.

## Testing

```bash
mvn test                  # unit and web-layer tests, no API calls
mvn test -Dlive=true      # also runs the live analysis test (needs ANTHROPIC_API_KEY, about $0.04)
```

- Agent tests record the request each agent would send and check its tools, prompt and input,
  for example that the analysis, synthesis and report agents have no tools and receive their input without
  truncation, and that the coordinator can only delegate.
- A flow test runs the whole coordinator loop against a scripted model (no API calls) and checks that the
  run ends right after the report, that a report with citation problems is revised once, and that the budget
  ceiling stops the run.
- Flow tests also cover the fact-check (it runs after the report, its issues are fixed, a worse correction
  is not kept, the report survives a skipped fact-check) and refinement passes (the previous report reaches
  the synthesis, the fact-check sees every pass's evidence).
- `IterativeResearchTest` covers every stop condition, the best-pass choice and the saved report;
  `EvaluatorAgentTest` and `FactCheckAgentTest` cover the prompts and the rules enforced in code.
- `ReportValidatorTest` covers each citation check; `ReportMarkdownTest` covers the rendered report.
- `UsageLimiterTest` covers each limit with a clock the test moves (per-minute window, concurrent requests,
  reservation and real cost, midnight UTC); `ApiKeysTest` covers key lookup and the startup checks;
  `ApiAccessTest` covers `401`, `429`, `Retry-After` and `/usage` on the web layer.
- `JobServiceTest` covers the job lifecycle, cost charging, failures, ownership, limits counted from
  submission, a full queue and retention; `JobControllerTest` submits and polls jobs over HTTP.
- [`postman/failure-handling-test-cases.md`](postman/failure-handling-test-cases.md) documents manual cases
  for a clean run, the budget ceiling and a search agent that cannot search, with the results observed in
  live runs. `ResearchControllerTest` pins each observed response.
- The live test gives the analysis agent fictional sources with a planted agreement, contradiction
  and gap, and checks that it finds all three and cites no source it was not given.
- [`postman/claude-research-agents.postman_collection.json`](postman/claude-research-agents.postman_collection.json)
  contains requests with assertions for every endpoint. Set its `apiKey` variable to a configured key.
  The access and validation folders make no API calls.

## Project structure

```
src/main/java/com/researchagents
├── access
│   ├── ApiKeyFilter.java          rejects /api/ requests without a known API key
│   ├── ApiKeys.java               finds the client of a key by its SHA-256 hash
│   └── UsageLimiter.java          per-client requests per minute, concurrency and daily budget
├── agent
│   ├── ResearchCoordinator.java   coordinator: tool loop, parallel delegation, budgets
│   ├── SearchAgent.java           web search agent
│   ├── AnalysisAgent.java         analysis agent (no tools)
│   ├── SynthesisAgent.java        synthesis agent: combines analyses, resolves conflicts (no tools)
│   ├── ReportAgent.java           report agent: cited report as JSON (no tools)
│   ├── FactCheckAgent.java        fact-check agent: claims vs their sources (no tools)
│   ├── EvaluatorAgent.java        standalone grader: score, follow-up queries (no tools)
│   ├── IterativeResearch.java     refinement loop: evaluate, research the gaps, merge, stop conditions
│   ├── ReportValidator.java       citation checks in plain Java
│   ├── ReportMarkdown.java        renders the JSON report as Markdown
│   ├── ResearchPipeline.java      fixed search -> analysis strategy
│   ├── ClaudeRequestFactory.java  shared request settings (model, fallback)
│   └── CostCalculator.java        token and web-search cost estimates
├── api
│   ├── ResearchController.java    synchronous REST endpoints
│   ├── JobController.java         background jobs: submit, poll, list
│   ├── JobService.java            job queue, workers, results, retention
│   ├── ResearchTasks.java         the four kinds of work, their cost ceiling and real cost
│   ├── ApiExceptionHandler.java   problem-detail error mapping
│   └── dto                        request and response records
└── config                         Anthropic client and typed configuration
```

## Built with

- [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java) and the Claude Messages API
  (custom tools, server-side web search, server-side fallback)
- Spring Boot 3.5, Java 21 virtual threads

## License

[MIT](LICENSE) © Khalil ALMAASALI
