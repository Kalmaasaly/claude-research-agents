# Claude Research Agents

[![CI](https://github.com/Kalmaasaly/claude-research-agents/actions/workflows/ci.yml/badge.svg)](https://github.com/Kalmaasaly/claude-research-agents/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-green)
![License: MIT](https://img.shields.io/badge/License-MIT-yellow)

A Spring Boot service that answers research questions with a team of Claude agents.
A **coordinator** agent splits a question into subtasks and delegates them to a **search** agent
(live web search) and an **analysis** agent (finds agreement, contradictions and gaps across sources),
then combines their work into one answer with a full trace of who did what and what it cost.

The same agents are also exposed as a fixed **pipeline** and as plain **search**, so the three
orchestration strategies can be compared on the same question.

## How it works

```mermaid
flowchart LR
    Q([Question]) --> C
    subgraph Coordinator["Coordinator agent (Claude)"]
        C[Plan, delegate, combine]
    end
    C -- "search_agent(topic)" --> S1[Search agent<br/>web search]
    C -- "search_agent(topic)" --> S2[Search agent<br/>web search]
    S1 -- "summary + search_id" --> C
    S2 -- "summary + search_id" --> C
    C -- "analysis_agent(search_ids)" --> A[Analysis agent<br/>no tools]
    S1 -. "full results (Java)" .-> A
    S2 -. "full results (Java)" .-> A
    A -- findings --> C
    C --> R([Answer + delegation trace])
```

1. The coordinator model receives the question and two tools, `search_agent` and `analysis_agent`.
   It has **no web search of its own**, so it can only plan and delegate.
2. Searches requested in the same turn run **in parallel** on virtual threads.
3. Each search returns only a short summary (`search_id`, titles, URLs) to the coordinator.
   The **full results stay in the service** and are passed to the analysis agent unchanged, selected by
   `search_id`, so nothing is lost or paraphrased between agents and the coordinator's context stays small.
4. The analysis agent has **no tools**: every finding must come from the sources it was given.
5. The coordinator writes the final answer. The loop is bounded by configurable limits on turns,
   searches and analyses; requests over budget are rejected with a message the coordinator can act on.

```mermaid
sequenceDiagram
    participant U as Client
    participant C as Coordinator
    participant S as Search agent
    participant A as Analysis agent
    U->>C: Compare solid-state and sodium-ion batteries
    par in parallel
        C->>S: search_agent("solid-state batteries")
        C->>S: search_agent("sodium-ion batteries")
    end
    S-->>C: search_id 1, sources
    S-->>C: search_id 2, sources
    C->>A: analysis_agent(search_ids [1, 2])
    A-->>C: agreements, contradictions, gaps
    C-->>U: answer + delegations + cost
```

## API

All endpoints accept `POST` with `{"question": "..."}` (1-2000 characters) and return JSON.
Errors use [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details.

| Endpoint | Strategy | Who decides the steps |
|---|---|---|
| `POST /api/v1/research` | Coordinator delegates to search and analysis agents | Claude |
| `POST /api/v1/research/pipeline` | One search, then one analysis | Fixed |
| `POST /api/v1/search` | Search only: sources and summaries | Fixed |

### Example

```bash
curl -X POST http://localhost:8080/api/v1/research \
  -H "Content-Type: application/json" \
  -d '{"question": "Compare solid-state and sodium-ion batteries for electric vehicles. Cover cost, safety and range."}'
```

Response (shortened):

```json
{
  "answer": "## Solid-state vs sodium-ion ... | Criterion | Solid-state | Sodium-ion | ...",
  "stopReason": "end_turn",
  "coordinatorTurns": 3,
  "delegations": [
    { "step": 1, "agent": "search_agent", "task": "solid-state batteries for EVs: cost, safety, range",
      "status": "COMPLETED", "searchId": 1, "sourcesFound": 7, "durationMs": 48210, "costUsd": 0.21 },
    { "step": 2, "agent": "search_agent", "task": "sodium-ion batteries for EVs: cost, safety, range",
      "status": "COMPLETED", "searchId": 2, "sourcesFound": 6, "durationMs": 45903, "costUsd": 0.19 },
    { "step": 3, "agent": "analysis_agent", "task": "compare on cost, safety and range",
      "status": "COMPLETED", "durationMs": 31877, "costUsd": 0.05 }
  ],
  "coordinatorUsage": { "inputTokens": 6120, "outputTokens": 1840, "webSearches": 0, "estimatedCostUsd": 0.0613 },
  "totalUsage": { "inputTokens": 61480, "outputTokens": 9230, "webSearches": 18, "estimatedCostUsd": 0.5106 },
  "durationMs": 96512
}
```

Values are illustrative; answers, sources and costs vary between runs. Cost figures are estimates
computed from the prices in `application.yml`.

## Getting started

Requirements: Java 21, Maven 3.9+, an [Anthropic API key](https://console.anthropic.com/).

```bash
export ANTHROPIC_API_KEY=sk-ant-...      # PowerShell: $env:ANTHROPIC_API_KEY="sk-ant-..."
mvn spring-boot:run
```

The service starts on `http://localhost:8080`.

### Docker

```bash
docker build -t claude-research-agents .
docker run -p 8080:8080 -e ANTHROPIC_API_KEY claude-research-agents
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
| `research.coordinator.max-turns` | `10` | Coordinator model calls per request |
| `research.coordinator.max-search-delegations` | `4` | Search tasks per request |
| `research.coordinator.max-analysis-delegations` | `2` | Analysis tasks per request |
| `research.pricing.*` | Haiku 4.5 list prices | Used only for cost estimates |

Requests on Opus, Sonnet and Fable models use the API's server-side fallback, so a request declined by a
safety classifier is retried on a fallback model within the same call. Haiku models have no fallback, so it is not sent.

## Testing

```bash
mvn test                  # unit and web-layer tests, no API calls
mvn test -Dlive=true      # also runs the live analysis test (needs ANTHROPIC_API_KEY, about $0.04)
```

- Agent tests record the request each agent would send and check its tools, prompt and input,
  for example that the analysis agent has no tools and receives every source without truncation,
  and that the coordinator can only delegate.
- The live test gives the analysis agent fictional sources with a planted agreement, contradiction
  and gap, and checks that it finds all three and cites no source it was not given.
- [`postman/claude-research-agents.postman_collection.json`](postman/claude-research-agents.postman_collection.json)
  contains requests with assertions for every endpoint. The validation folder makes no API calls.

## Project structure

```
src/main/java/com/researchagents
├── agent
│   ├── ResearchCoordinator.java   coordinator: tool loop, parallel delegation, budgets
│   ├── SearchAgent.java           web search agent
│   ├── AnalysisAgent.java         analysis agent (no tools)
│   ├── ResearchPipeline.java      fixed search -> analysis strategy
│   ├── ClaudeRequestFactory.java  shared request settings (model, fallback)
│   └── CostCalculator.java        token and web-search cost estimates
├── api
│   ├── ResearchController.java    REST endpoints
│   ├── ApiExceptionHandler.java   problem-detail error mapping
│   └── dto                        request and response records
└── config                         Anthropic client and typed configuration
```

## Built with

- [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java) and the Claude Messages API
  (custom tools, server-side web search, server-side fallback)
- Spring Boot 3.5, Java 21 virtual threads

## License

[MIT](LICENSE)
