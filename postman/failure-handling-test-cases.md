# Failure handling: test cases

Manual test cases for `POST /api/v1/research`, covering how a run succeeds, how it is stopped by the
budget ceiling, and how it fails when the search agent cannot search. Each case has a matching
automated test in `ResearchControllerTest` (`case0_...`, `case1_...`, `case2_...`) that pins the
response shape observed in a live run.

## Setup

```
POST http://localhost:8080/api/v1/research
Content-Type: application/json

{
  "question": "What does the evidence say about the impact of AI coding assistants on software developer productivity and code quality?"
}
```

Set the Postman request timeout to 0 (no limit): a full run takes 2-4 minutes.

Start the application from the project folder. To change a setting for one run, pass it as an argument.
In PowerShell the whole `-D...` argument must be quoted:

```powershell
mvn spring-boot:run
mvn spring-boot:run "-Dspring-boot.run.arguments=--research.coordinator.max-budget-usd=0.05"
```

Only one instance can use port 8080; stop the previous one first.

## Case 0: clean run

Settings: defaults.

| Check | Expected |
|---|---|
| `stopReason` | `report_completed` |
| `answer` | Markdown report: Executive Summary, Findings, Conflicting Evidence, Confidence and Limitations, References |
| Citations | ` [1]` in the text, `[1] Title. URL (date)` in References |
| `validation.passed` | `true` |
| `validation.retried` | `true` only if the first report had problems |

Observed: `report_completed`, 4 coordinator turns, about 2.5 minutes, **$0.42**. The first report listed
the same source as [19] and [20]; the validator reported
`Reference [20] has the same URL as reference [19]; merge them into one reference.`, the report agent
fixed it in one revision and the second version passed. After the merge the reference numbers skip 20;
every citation still resolves, so the report is valid.

## Case 1: budget ceiling

Settings: `research.coordinator.max-budget-usd=0.05`.

| Check | Expected |
|---|---|
| `stopReason` | `budget_exceeded` |
| `answer` | states the amount spent and the budget, and advises reducing the scope or raising `max-budget-usd` rather than retrying |
| `validation` | `null` (no report) |
| `coordinatorTurns` | `1` |

Observed: stopped after the first turn, **$0.34 spent with a $0.05 budget**. The coordinator started four
searches in parallel in its first turn; nothing had been spent when they started, so all four ran. The
budget is checked between turns: it stops the next turn, not work that is already running.

The real worst case of a run is therefore the budget plus one turn of parallel work: with the default
budget of $1.00 and up to four searches (about $0.30), about **$1.30**.

## Case 2: search agent cannot search

Settings: `research.search.web-search-enabled=false`. The server logs
`Web search is disabled ... the search agent cannot search for: <topic>` for every search.

| Check | Expected |
|---|---|
| Search delegations | `COMPLETED` with `sourcesFound: 0` |
| Extra searches | `REJECTED` once `max-search-delegations` is used up |
| `stopReason` | not `report_completed` |
| `validation` | `null` (no report) |

Observed: HTTP 200, `end_turn`, 3 coordinator turns, 22 seconds, **$0.02**. Four searches found nothing;
the coordinator asked for two more on new topics and both were rejected by the search cap, which is what
ended the attempt. It then answered from its own knowledge, with no citations or references.

This is the case to watch: the response is HTTP 200 and reads like an answer, but it is not a report.

## Failure signals

A run has to be judged on more than the HTTP status:

| Signal | Where | Failure when |
|---|---|---|
| Run status | `stopReason` | anything other than `report_completed` (`end_turn`, `max_turns`, `budget_exceeded`) |
| Missing output | `validation` | `null`: no report was written |
| Citation check | `validation.problems` | not empty |
| Cost | `totalUsage.estimatedCostUsd` | far from a normal run (about $0.20-0.45), in either direction |

In case 2 the run status and the missing report showed the failure; the HTTP status (200) did not. Its cost
was about 95% below a normal run because the agents did almost no work.
