# ResearchDesk

[![CI](https://github.com/Kalmaasaly/claude-research-agents/actions/workflows/ci.yml/badge.svg)](https://github.com/Kalmaasaly/claude-research-agents/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-green)
![License: MIT](https://img.shields.io/badge/License-MIT-yellow)

**Ask a question, get a research report in minutes, with every claim cited and fact-checked.**

## What ResearchDesk is

ResearchDesk turns a question into a research report in 1 to 10 minutes. Every claim in the report cites its
source, and every citation is checked against a summary of that source made during the search.

Behind the scenes, a team of AI agents powered by Claude does the work a human researcher would: it searches
the web, reads and compares sources, resolves disagreements, writes the report and checks it. People use it
through a simple web page; programs use it through an API.

## Why use it

ResearchDesk gives you a sourced, checked report in minutes, for less than a dollar in most cases.

**For the people asking questions**

- **Hours of reading in minutes.** A standard report takes 1 to 3 minutes; a thorough one 5 to 10.
- **Every claim has a source.** Findings carry numbered citations with links, so you can check anything yourself.
- **Mistakes are caught before you see them.** A fact-check agent compares each claim with its source and fixes
  or removes what does not match.
- **Honest about uncertainty.** Reports show where sources disagree, how confident each conclusion is, and what
  is still unknown.
- **Better reports on demand.** The thorough option grades its own report, researches the gaps and improves it,
  up to 3 times.
- **Easy to use and keep.** Ask from the web page, then copy or download the report as Markdown. Earlier reports
  stay in your history.

**For you, the operator**

- **Ready to sell.** Each customer gets their own API key and limits: requests per minute, jobs at once, and
  dollars per day.
- **Your bill is protected.** A daily spending cap covers all customers together, and you get an alert at 80% and
  when it is reached.
- **Easy to manage.** Add customers, change their limits or switch off a key at once, without restarting.
- **Billing data included.** Download each customer's requests and costs per day as a spreadsheet.
- **Problems are easy to trace.** Customers see a clear message with a reference code; your log shows the cause
  under the same code.
- **One-click hosting.** A ready-made Render setup creates the service and its database, with HTTPS.

## Who it is for

ResearchDesk suits anyone who needs a reliable overview of a topic quickly and wants to see where each fact
comes from.

| Who | Example question |
|---|---|
| Analysts and consultants | Compare solid-state and sodium-ion batteries for electric vehicles: cost, safety and range. |
| Product and strategy teams | What does the evidence say about AI coding assistants and developer productivity? |
| Founders and investors | Who are the main players in heat pumps in Europe, and how fast is the market growing? |
| Writers and students | How effective are four-day work weeks, according to trials run since 2019? |
| Policy and HR teams | How do passkeys replace passwords, and how widely are they adopted? |

It does not replace expert advice: reports are written by AI and can contain mistakes, so check important
decisions against the cited sources.

## Contents

| Section | What you will find |
|---|---|
| [Get started](#get-started) | Three ways to run it: on your computer, with Docker, or online with Render |
| [Give people access](#give-people-access) | Your admin key, adding customers, limits and billing |
| [Costs, safety and monitoring](#costs-safety-and-monitoring) | What a report costs, spending caps, alerts and the health check |
| [Before you start selling](#before-you-start-selling) | The steps left for you, legal pages included |
| [How it works](#how-it-works) | The agents, step by step, and how a thorough report improves itself |
| [Web page](#web-page) and [API](#api) | Using ResearchDesk from a browser or a program |
| [Scripts](#scripts), [Configuration](#configuration), [Testing](#testing) | For operators and developers |

## Get started

Choose the option that fits: try it on your computer in 5 minutes, run it with a database using Docker, or put it
online for customers with Render.

### Option 1: Try it on your own computer

This is the quickest way to see ResearchDesk working. It runs in test mode: no API keys or limits, and nothing is
saved when it stops.

**You need:** Java 21, Maven 3.9 or newer, and an [Anthropic API key](https://console.anthropic.com/) with credit.

```bash
git clone https://github.com/Kalmaasaly/claude-research-agents.git
cd claude-research-agents
export ANTHROPIC_API_KEY=sk-ant-...     # PowerShell: $env:ANTHROPIC_API_KEY="sk-ant-..."
export ACCESS_ENABLED=false            # PowerShell: $env:ACCESS_ENABLED="false"   (test mode only)
mvn spring-boot:run
```

Open [http://localhost:8080](http://localhost:8080), type a question and click **Start research**.

Each report uses real Anthropic credit: about $0.20 to $0.45 for a standard report, and usually $0.50 to $1.50
for a thorough one. If you see "temporarily unavailable", the most common cause is an empty Anthropic balance:
search the log for the reference code to see the exact reason.

### Option 2: Run it with a database (Docker)

This runs the full service with PostgreSQL, so customers, reports and usage are kept after a restart. It works on
your computer or on any server with Docker.

**You need:** Docker, an Anthropic API key, and an [admin key](#your-admin-key).

1. In the project folder, create a file named `.env` (Git ignores it):

   ```
   ANTHROPIC_API_KEY=sk-ant-...
   ACCESS_ADMIN_KEY_SHA256=<the hash of your admin key>
   DB_PASSWORD=<a long random password>
   ```

2. Start it: `docker compose up -d --build`
3. Open [http://localhost:8080](http://localhost:8080) and check that it loads.
4. [Add your first customer](#add-and-manage-customers) and paste their key into the web page.

On a public server, put HTTPS in front of port 8080, for example with Caddy.

### Option 3: Put it online with Render

This is the recommended way to offer ResearchDesk to customers. `render.yaml` is a ready-made
[Render Blueprint](https://render.com/docs/blueprint-spec): it creates the web service (built from the
`Dockerfile`) and its PostgreSQL database in Frankfurt, with HTTPS, and Render restarts the service whenever
the health check fails.

1. Create an account at [render.com](https://render.com) and connect your GitHub account.
2. Choose **New**, then **Blueprint**, and pick this repository.
3. Render asks for three secret values:
   - `ANTHROPIC_API_KEY`: your Anthropic key. Also set a monthly spending limit in the Anthropic console.
   - `ACCESS_ADMIN_KEY_SHA256`: the hash of your [admin key](#your-admin-key).
   - `OPS_ALERT_WEBHOOK_URL`: a Slack or Discord incoming webhook for [alerts](#costs-safety-and-monitoring),
     or leave it empty.
4. Click **Apply**. The first deploy builds the app and creates the database tables.
5. Open the service's address, [add your first customer](#add-and-manage-customers), and run the
   [smoke test](#scripts) against it.
6. Optional: add your own domain in the service settings.

`render.yaml` uses the smallest paid plans: a `0.5c-512mb` web service (about $7 a month) and a `0.1c-256mb`
database with PostgreSQL 17 (about $6 a month). Render's free plans do not suit a paid service: a free web
service sleeps after 15 minutes without visits, and a free database is deleted after 30 days. Render connects
the service to its database through `DATABASE_URL`. Every change merged into `main` is deployed automatically; jobs
running during a deploy are marked as failed and can be submitted again.

## Give people access

You control who can use ResearchDesk with one secret admin key; each customer then gets their own API key.
Customers and their limits are stored with the rest of the data (in PostgreSQL with the `postgres` profile),
and only a SHA-256 fingerprint of each key is kept, never the key itself.

### Your admin key

Create it once, keep it in a password manager, and give only its hash to the server as
`ACCESS_ADMIN_KEY_SHA256`. With access enabled, the service refuses to start without it.

On Windows, run `.\scripts\new-admin-key.ps1`: it prints a new key and its hash, and saves nothing. Or do the
same by hand:

```bash
KEY="rd_admin_$(openssl rand -hex 24)"; echo "$KEY"   # keep this secret
printf %s "$KEY" | sha256sum                          # the value of ACCESS_ADMIN_KEY_SHA256
```

PowerShell:

```powershell
$b = [byte[]]::new(24); [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
$key = "rd_admin_" + -join ($b | % { "{0:x2}" -f $_ }); $key
-join ([Security.Cryptography.SHA256]::Create().ComputeHash([Text.Encoding]::UTF8.GetBytes($key)) | % { "{0:x2}" -f $_ })
```

### Add and manage customers

The easiest way is the admin page at `/admin.html` (for example
`https://researchdesk-test.onrender.com/admin.html`): enter your admin key, then add customers, change their limits,
replace a key, switch a customer off or on, and see or download usage. The key is kept in that browser tab only.
The same actions are available from the command line:

Send your admin key as `X-Admin-Key: <key>` or `Authorization: Bearer <key>`. If no admin key is configured,
`/admin/**` answers `404`. Every change applies immediately, without a restart.

```bash
curl -X POST https://<your-service>/admin/v1/clients -H "X-Admin-Key: $ADMIN_KEY" \
  -H "Content-Type: application/json" -d '{"id": "acme", "dailyBudgetUsd": 10}'
# {"client":{"id":"acme","requestsPerMinute":10,"maxConcurrent":2,"dailyBudgetUsd":10.0,"active":true,...},
#  "apiKey":"rd_3f9c..."}
```

The reply contains the customer's API key, **shown only once**: send it to them securely. They paste it into
the web page, or send it from their programs as `Authorization: Bearer <key>` or `X-API-Key: <key>`.

| Task | Request |
|---|---|
| Add a customer (limits optional) | `POST /admin/v1/clients` with `{"id": "acme", "requestsPerMinute": 10, "maxConcurrent": 2, "dailyBudgetUsd": 5}` |
| See all customers and their limits (never keys) | `GET /admin/v1/clients` |
| See one customer | `GET /admin/v1/clients/{id}` |
| Change limits | `PATCH /admin/v1/clients/{id}` with, for example, `{"dailyBudgetUsd": 20}` |
| Replace a lost or leaked key (also reactivates the customer) | `POST /admin/v1/clients/{id}/key` |
| Switch a customer off (their history is kept) | `DELETE /admin/v1/clients/{id}` |
| Usage per customer per day (default: this month) | `GET /admin/v1/usage?from=2026-12-01&to=2026-12-31`, add `&format=csv` for a spreadsheet |

### Customer limits

| Limit | Default | Meaning |
|---|---|---|
| `requestsPerMinute` | `10` | Requests accepted in any 60 seconds |
| `maxConcurrent` | `2` | Requests and jobs queued or running at the same time |
| `dailyBudgetUsd` | `5.00` | Estimated spending per UTC day |

The defaults for new customers come from `access.default-*`. Before a request starts, the most it can cost is
reserved against the customer's daily budget: `research.coordinator.max-budget-usd` for `/research`,
`/research/pipeline` and `/search`, and `research.refinement.max-total-usd` for `/research/refine`. When it ends,
its real cost (`totalUsage.estimatedCostUsd`) is recorded and the reservation released, so requests running in
parallel cannot pass the budget together. A run can still go slightly over its own ceiling (work already running
in parallel finishes), so the daily budget can be passed by that much. Failed requests are not charged
to the customer, but what they had already spent counts toward the global daily budget. A
customer whose daily budget is lower than `max-total-usd` cannot use thorough reports.

Spending is read from the usage records, so it survives restarts. Requests per minute, running requests and
reservations are kept in memory, so run a single instance.

### Billing

There is no payment system yet. Once a month, download `GET /admin/v1/usage?format=csv` (requests and estimated
cost per customer per day) and invoice from it. A row without a customer is spending you carry yourself, mostly
failed requests. Costs are estimates from `research.pricing.*`, so compare the
total with your Anthropic console.

For local testing only, `ACCESS_ENABLED=false` turns keys and limits off.

## Costs, safety and monitoring

The main running cost is Anthropic usage, and ResearchDesk limits it at three levels: per report, per customer
and for the whole service.

| Report type | Typical time | Typical cost | Maximum cost |
|---|---|---|---|
| Standard | 1 to 3 minutes | $0.20 to $0.45 | about $1.00 (`max-budget-usd`) |
| Thorough | 5 to 10 minutes | $0.50 to $1.50 | $3.50 (`max-total-usd`) |

- **Per customer:** each customer has a daily budget, and a job's maximum cost is reserved before it starts
  (see [Customer limits](#customer-limits)).
- **Whole service:** `ops.global-daily-budget-usd` (`OPS_GLOBAL_DAILY_BUDGET_USD`, default $50) caps the
  spending of all customers together per UTC day. Past it, new requests get `503` until midnight UTC. Set it
  below your Anthropic monthly limit divided by 30.
- **Alerts:** written to the log at `ERROR` level with `ALERT [...]`, and posted to `OPS_ALERT_WEBHOOK_URL` when
  it is set. You are alerted when the Anthropic key is rejected, when Anthropic refuses requests (for example,
  an empty balance), when spending passes `ops.spend-alert-percent` (80%) of the daily cap, and when the cap is
  reached. The same alert is sent at most once an hour, and alerts contain no customer data.
- **Health check:** `GET /actuator/health` is public and answers `{"status":"UP"}`, or `503` when the database
  is down. No other actuator endpoint is exposed.
- **Error references:** customers never see internal details. When the agents or the Claude API fail, the error
  shows a general message and an `errorId`; search your log for it to find the cause.
- **Security:** customer keys are stored only as SHA-256 fingerprints. The web page's Content-Security-Policy
  runs only its own script, framing is blocked, and links in reports open only `http(s)` addresses.
- **Retention:** finished jobs are deleted after `jobs.retention` (90 days with PostgreSQL).

## Before you start selling

The software is ready; these steps are yours to complete before the first paying customer.

- [ ] Add credit to your Anthropic account and set a monthly spending limit in the Anthropic console.
- [ ] Create your [admin key](#your-admin-key) and store it in a password manager.
- [ ] [Deploy on Render](#option-3-put-it-online-with-render) and add your own domain.
- [ ] Set up a Slack or Discord webhook for alerts.
- [ ] Run the [smoke test](#scripts) with `-Live` against the live service (about $0.20 to $0.45).
- [ ] Run the [fact-check comparison](#scripts) (about $3 to $9) to measure report quality.
- [ ] Fill in the `[placeholders]` in `/terms.html` and `/privacy.html`. They are draft templates, not legal
      advice: have a lawyer review them for your country.
- [ ] Decide your prices, using the costs above and the usage CSV.
- [ ] Find a first group of customers in one niche and test whether they will pay.

The product name is ResearchDesk; "Powered by Claude" describes the model it uses.

## How it works

A coordinator agent splits the question into topics and hands each step to a specialist agent. The full search
results stay inside the service, so nothing is lost or paraphrased between steps, and code checks the work at
the end. The same agents are also available as a fixed **pipeline** and as plain **search**, so the three
approaches can be compared on the same question.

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
   is cited, every citation resolves to a reference, every reference is cited, every URL is well formed and was
   returned by a web search, and no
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

## Web page

The web page at `/` is for people who do not use the API:

1. Paste your API key once. It is kept in that browser only.
2. Write a question, choose a standard or thorough report, and choose whether to fact-check.
3. Click **Start research**. The page follows the job; you can leave and come back.
4. Read the report with its cost, time and scores, then copy the Markdown or download it.

"Your recent reports" lists your earlier reports and today's spending. Links in reports open only `http(s)`
addresses, and the page runs only its own script, so a report cannot run code in your browser. The footer links
to the [draft legal pages](#before-you-start-selling).

## API

Every request needs an API key (see [Give people access](#give-people-access)), sent as
`Authorization: Bearer <key>` or `X-API-Key: <key>`.
The research endpoints accept `POST` with `{"question": "..."}` (1-2000 characters) and return JSON.
`/research` and `/research/refine` also accept `"factCheck": true|false` to override
`research.fact-check.enabled`, so the same question can be compared with and without the fact-check agent.
Errors use [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details. They say only what the caller can
act on: when the agents or the Claude API fail, `detail` is a general message and `errorId` matches the line in
the server log that has the cause.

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
synchronous endpoint would have returned (for example `502` when the research could not be completed, with
its `errorId`); the `GET` itself still returns `200`. A job belongs to the API key that created it: another key gets `404`.

The caller's limits apply when the job is **submitted**: an over-limit job is refused with `429` and never
queued. Queued and running jobs both count toward `max-concurrent` and reserve their cost against the daily
budget until they finish. When every worker is busy and the queue is full, a new job gets `503` with
`Retry-After`.

With the `postgres` profile, jobs and their results are stored in PostgreSQL and kept for `jobs.retention`
(90 days): they are each caller's report history. A job that was queued or running when the service stopped
is marked `FAILED` ("submit it again") when it starts again. Without the profile, jobs are kept in memory for
24 hours and a restart loses them.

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

## Scripts

PowerShell scripts for a running server (Windows PowerShell 5.1 or PowerShell 7):

```powershell
# Free checks: health, web page, API key handling, usage, validation
.\scripts\smoke-test.ps1 -BaseUrl https://<your-service> -ApiKey rd_...
# Also one real research job, about $0.20-$0.45 of Anthropic credits
.\scripts\smoke-test.ps1 -BaseUrl https://<your-service> -ApiKey rd_... -Live

# Quality: each question as a thorough report with and without fact-check (asks before spending, roughly
# $3-$9 for the 3 default questions); prints scores, issues, time and cost and saves a CSV
.\scripts\compare-fact-check.ps1 -BaseUrl https://<your-service> -ApiKey rd_...
```

Raise the caller's daily budget before the comparison: each refine job reserves $3.50.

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
| `access.enabled` | `true` | Requires an API key and applies the per-caller limits; `false` for local development only |
| `access.admin-key-sha256` | none | SHA-256 of the admin key (`ACCESS_ADMIN_KEY_SHA256`); required when access is enabled |
| `access.default-*` | `10`, `2`, `5.00` | Limits of a new caller when the admin gives none |
| `ops.global-daily-budget-usd` | `50.00` | Spending of all callers together per UTC day; past it, `503` until midnight |
| `ops.spend-alert-percent` | `80` | Alert when today's spending passes this share of the global budget |
| `ops.alert-webhook-url` | none | Slack or Discord webhook for alerts (`OPS_ALERT_WEBHOOK_URL`) |
| `jobs.workers` | `4` | Jobs running at the same time, across all callers |
| `jobs.queue-capacity` | `100` | Jobs waiting for a worker; past it a new job gets `503` |
| `jobs.retention` | `24h` (`90d` with PostgreSQL) | How long a finished job and its result can be read |
| `SPRING_PROFILES_ACTIVE` | none | `postgres` stores everything in PostgreSQL, given as `DATABASE_URL` (`postgresql://user:password@host[:port]/database`) or as `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD` |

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
  submission, a full queue, retention and jobs left unfinished by a restart; `JobControllerTest` submits and
  polls jobs over HTTP.
- `AdminControllerTest` covers the admin key, creating a caller whose key works at once, validation,
  changing limits, replacing and revoking keys, and the usage report as JSON and CSV.
- `PostgresStoresTest` starts the whole service with the `postgres` profile against PostgreSQL in Docker
  (Testcontainers): Flyway creates the tables and each store reads back what it wrote. It is skipped when
  Docker is not available.
- `UsageLimiterTest` also covers the global daily budget, its alerts, and budgets surviving a restart;
  `WebPageTest` checks the page is public and served with the security headers.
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
│   ├── ApiKeyFilter.java          rejects /api/ requests without the key of an active caller
│   ├── AdminKeyFilter.java        protects /admin/ with the admin key
│   ├── ApiKeys.java               creates keys, compares them by SHA-256 hash
│   └── UsageLimiter.java          per-caller limits, daily budgets and the global daily budget
├── admin
│   └── AdminController.java       callers (create, limits, key, revoke) and usage for billing
├── ops
│   └── OpsAlerts.java             alerts to the log and a Slack or Discord webhook
├── store                          callers, jobs and usage: PostgreSQL (Jdbc*) or in memory (Memory*)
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
└── config                         Anthropic client, typed configuration, security headers

src/main/resources
├── static                         web page (index.html, app.js, app.css), terms.html, privacy.html
├── db/migration                   Flyway migrations for PostgreSQL
├── application.yml                defaults (in-memory storage)
└── application-postgres.yml       the postgres profile
```

## Built with

- [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java) and the Claude Messages API
  (custom tools, server-side web search, server-side fallback)
- Spring Boot 3.5, Java 21 virtual threads

## License

[MIT](LICENSE) © Khalil ALMAASALI
