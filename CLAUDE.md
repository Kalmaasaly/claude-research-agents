# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

ResearchDesk: a Spring Boot service (Java 21, Maven, `anthropic-java`) where a Claude coordinator agent
delegates web research to specialist agents and returns a cited, fact-checked Markdown report. It is sold to
customers through per-customer API keys. README.md is the user-facing guide (setup, API, configuration table).

## Commands

```bash
mvn -B verify                                   # what CI runs: all unit and web-layer tests, no API calls
mvn test -Dtest=JobServiceTest                  # one test class
mvn test -Dtest=ReportValidatorTest#methodName  # one test method
mvn -B package -DskipTests                      # builds target/claude-research-agents-1.0.0.jar
mvn test -Dlive=true                            # also AnalysisAgentLiveTest: needs ANTHROPIC_API_KEY, spends credit
```

- Run locally with access enforced and a test admin key (the hash is of the string `admin-key`):
  `ACCESS_ENABLED=true ANTHROPIC_API_KEY=dummy ACCESS_ADMIN_KEY_SHA256=69a5265506c94c77b787a7d7377b7685a0eff82e33920a71e7ee22cd6154953e java -jar target/claude-research-agents-1.0.0.jar`.
  The app starts without a real Anthropic key; only research calls fail.
- `PostgresStoresTest` needs Docker (Testcontainers) and is skipped without it. The 5 skipped tests in a normal
  run are the live/Docker ones.
- `scripts/*.ps1` run against a deployed server; `smoke-test.ps1 -Live` and `compare-fact-check.ps1` spend
  Anthropic credit.

## Do not spend Anthropic credit

Never run live tests, `-Live` smoke tests, `compare-fact-check.ps1`, or real research requests: the owner runs
those. Test agent behaviour with the scripted model in `ResearchCoordinatorFlowTest` / `TestFixtures` instead.

## Architecture

**Agents (`agent/`).** `ResearchCoordinator` runs a tool loop where the coordinator model has no web search,
only four delegation tools (`search_agent`, `analysis_agent`, `synthesis_agent`, `report_agent`, plus
`fact_check_agent` when enabled). The key design rule: full search results, analyses and the synthesis stay in
Java memory and are passed to the next agent by id (`search_id`, `analysis_id`); the coordinator only sees short
summaries. Searches in one turn run in parallel on virtual threads. Synthesis, report and fact-check run at most
once per pass. The report agent returns JSON with a fixed schema; `ReportValidator` (plain Java) checks
citations and sends problems back once; `ReportMarkdown` renders it. A pass ends as soon as the report is
written and fact-checked; limits on turns, delegations and estimated cost (`CostCalculator`) bound the loop.
`IterativeResearch` wraps passes in an evaluate-and-refine loop with `EvaluatorAgent` (separate context) and
keeps the best-scoring pass. `ResearchPipeline` is a fixed search→analysis alternative for comparison.
All requests are built through `ClaudeRequestFactory` (model, server-side fallback).

**API (`api/`).** `ResearchController` serves synchronous endpoints; `JobController`/`JobService` run the same
work as background jobs on a bounded worker pool with a queue. `ResearchTasks` defines the four kinds of work,
each with a cost ceiling that is reserved up front and replaced by the real cost when it finishes.
`ApiExceptionHandler` maps everything to problem-detail responses that never leak internals.

**Access and spending (`access/`, `ops/`).** `ApiKeyFilter` guards `/api/**` with customer keys (`rd_…`),
`AdminKeyFilter` guards `/admin/**` with the admin key. Keys are stored only as SHA-256 hashes. `UsageLimiter`
enforces per-customer requests/minute, concurrent jobs and daily budget (UTC days), plus a global daily budget
across all customers (`503` past it); `OpsAlerts` logs and posts to a webhook. `AdminController` creates
customers, changes limits, replaces keys (also reactivates a switched-off customer) and revokes keys; it never
returns a key except right after creating one.

**Storage (`store/`).** Each store has a `Memory*` implementation (`@Profile("!postgres")`, the default) and a
`Jdbc*` one (`@Profile("postgres")`). Schema changes go in a new Flyway migration under
`src/main/resources/db/migration`. `DatabaseUrlEnvironmentPostProcessor` (registered in
`META-INF/spring.factories`) turns a `DATABASE_URL` like `postgresql://user:pass@host/db` into the Spring
datasource settings; Render provides it.

**Web pages (`src/main/resources/static/`).** Plain HTML/JS/CSS, no build step. `SecurityHeadersFilter` sets a
CSP with `script-src 'self'`, so no inline scripts or handlers. `index.html`/`app.js` is the customer page;
`admin.html`/`admin.js` is the admin page (admin key kept in `sessionStorage`; server values are written with
`textContent`, never `innerHTML`). Destructive admin actions ask for confirmation inside the page, not with
browser dialogs. `WebPageTest` checks which files are served and their headers.

## Deployment

- `render.yaml` on `main` is the paid Render Blueprint. The free test deploy
  (https://researchdesk-test.onrender.com) builds from the `render-free-test` branch, whose `render.yaml` uses
  `plan: free`. To update the test site: merge `main` into `render-free-test` (keep its `plan: free`), push,
  then Manual Deploy in Render; there is no auto-deploy.
- `docker-compose.yml` runs the service with PostgreSQL 17. `scripts/new-admin-key.ps1` makes an admin key and
  the hash to configure as `ACCESS_ADMIN_KEY_SHA256`.

## Conventions

- Commit messages and PR descriptions have no Claude co-author or "Generated with Claude Code" lines.
- Commit, push, open PRs, merge and delete branches only when asked; CI (`.github/workflows/ci.yml`) runs
  `mvn -B verify` on every PR.
- User-facing text (README, page messages, errors) is plain English with short sentences.
