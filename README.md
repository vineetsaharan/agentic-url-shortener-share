# Agentic URL shortener

An agentic software-engineering system that builds, changes and governs a URL shortener. Agents do the work inside defined
limits; people approve what matters, answer what only they can answer, and own the result.

There are two layers:

| Layer | What it is | Where |
|-------|------------|-------|
| **Orchestrator** | A governed workflow engine: dependency graph with gates, parallel paths and joins, conditional steps, retries with backoff, fallback, rollback, safe-stop, human approval, questions to a person, plans that grow under approval, policy guardrails, a tamper-evident audit log, reliability metrics | `orchestrator-core`, `agents` |
| **The shortener** | The service the agents build and change: create, custom alias, expiry, 302 redirect, click analytics, accounts, and risk-based step-up sign-in | `shortener-service` |

## Try it

Prerequisite: **JDK 21** on your `PATH` (or `JAVA_HOME`). Nothing else; Maven comes from the wrapper.

```bash
scripts/run-scenario.sh greenfield      # Windows: scripts\run-scenario.cmd greenfield
scripts/run-scenario.sh brownfield
scripts/run-scenario.sh ambiguous
```

| Scenario | Starts from | Takes about |
|----------|-------------|-------------|
| `greenfield` | The requirements; builds the v1 shortener from nothing | 40 s |
| `brownfield` | The existing v1; adds risk-based step-up login, proving nothing broke | 85 s |
| `ambiguous` | "Make login more secure"; asks you questions, then the plan grows | 85 s |

[docs/SCENARIOS.md](docs/SCENARIOS.md) explains what each one demonstrates: decomposition, orchestration and validation.

You are the reviewer. The run stops and asks you to approve each high-impact step (and, in `ambiguous`, to answer questions
and approve the exact steps that would be added to the plan). Type `a` to approve, `r` to reject with a reason the agent
receives, `v 1` to read a proposed file, `s` to stop. If input ends, the run stops; it never approves or answers by default.

For an unattended run, add `--auto-approve-for-demo`. Approvals and answers are then recorded as `demo-auto-reviewer` and
`demo-auto-answerer`, and the report carries a warning: it is a demonstration, not review.

Each run leaves a folder under `runs/` with the working project (`workspace/`), the audit log (`audit.jsonl`), the documents and
records (`artifacts/`), and `report.md`. Samples: [greenfield](docs/samples/greenfield-demo-run.md),
[brownfield](docs/samples/brownfield-demo-run.md), [ambiguous](docs/samples/ambiguous-demo-run.md).

Options: `--skip-build`, `--approval-timeout <minutes>`, `--request "<text>"` (ambiguous), `--repo <dir>`, `--runs-dir <dir>`, `--help`.

## Run it from a browser: API and dashboard

The same runs can be started, watched and decided from a web dashboard backed by a REST API
([contract](orchestrator-api/specs/orchestrator-api.yaml)). People approve and answer there instead of at the console.

```bash
./mvnw -q -DskipTests package
cd dashboard && npm ci && npx ng build && cd ..
export ORCHESTRATOR_REVIEWERS_ALICE=<at least 16 random characters>   # one variable per reviewer
export ORCHESTRATOR_DASHBOARDDIRECTORY=dashboard/dist/dashboard/browser
java -jar orchestrator-api/target/orchestrator-api-0.1.0-SNAPSHOT.jar
```

Open <http://localhost:8090>, sign in with the token, and start a scenario. For dashboard development use `npx ng serve` in
`dashboard/` (it proxies `/api` to port 8090). On Windows PowerShell set the variables with `$env:NAME = '...'`.

- **Who decided is the token's owner**, never a name typed into a form or sent in a body. The service refuses to start with
  no reviewers configured, and tokens exist only in the environment.
- Runs started here never auto-approve. Safe-stop, approvals and answers are all filed in the hash-chained audit log under the
  reviewer's name; the dashboard shows the chain as verified or broken when a run finishes.
- **Runs survive a restart.** Their state is kept in a database: H2 in `data/orchestrator` by default, or PostgreSQL by setting
  `ORCHESTRATOR_DB_URL` (and `_USER`, `_PASSWORD`). After a restart, a run that was in progress shows as `INTERRUPTED` and one that
  was safe-stopped as `STOPPED`; either can be continued with `POST /api/runs/{id}/resume`. Nothing resumes by itself. Finished
  steps are kept, the rest run again, and the resume is refused (the run left as it was) if the audit log fails verification or
  the run was interrupted inside a step that may have changed the workspace. Run one service per database. Details and limits:
  [DECISIONS.md](docs/DECISIONS.md) D29 to D34. The dashboard does not have a resume button yet; use the API.

## Run the shortener itself

```bash
./mvnw -q -DskipTests package
java -Duser.timezone=UTC -jar shortener-service/target/shortener-service-0.1.0-SNAPSHOT.jar
```

Public API on `8080`; health and Prometheus metrics on `8081`. Configuration is by environment variable
(`SHORTENER_JWT_SECRET`, `SHORTENER_DB_URL`, ...); see `application.yml`. The API contract is
[specs/shortener-api.yaml](specs/shortener-api.yaml).

### Try the shortener in a browser

With the gateway in front (below, or the Docker Compose stack), open **<http://localhost:8000>**. It leads to a small page where you
paste a long web address and get a short link, optionally with a custom name and an expiry time, and where, after you sign in or
create an account, you see your links with how many times each was clicked. A sign-in from a device the system has not seen asks for a
one-time code, which on a local setup is written to the shortener's log. It is plain HTML, CSS and JavaScript served by the gateway
(DECISIONS D65); the API underneath is unchanged.

### Put the gateway in front

The [gateway](gateway/) is the public edge: it forwards only the routes the contract defines (and serves that page), refuses bad tokens before they
reach the shortener, limits requests per client, tags every request with a correlation id, and answers failures with short
problem responses that reveal nothing. Both services need the same signing secret, and the shortener must build its links
from the gateway's address.

```bash
export SHORTENER_JWT_SECRET=<at least 32 random characters>     # the same value for both
export SHORTENER_BASE_URL=http://localhost:8000                  # links point at the gateway, not past it
java -Duser.timezone=UTC -jar shortener-service/target/shortener-service-0.1.0-SNAPSHOT.jar
java -jar gateway/target/gateway-0.1.0-SNAPSHOT.jar              # in another terminal; listens on 8000
```

Use `http://localhost:8000` for everything; keep `8080` unreachable from outside. The gateway refuses to start without the
secret. Health and metrics are on `8100` (`/actuator/health`, `/actuator/prometheus`), never on the public port. Limits, the
shortener's address and timeouts are in [application.yml](gateway/src/main/resources/application.yml); the reasoning and the
known limits (per-instance rate limits, no circuit breaker) are in [DECISIONS.md](docs/DECISIONS.md) D35 to D42.

Step-up codes are written to the log by default so you can try the flow locally. That is for development only; a real
deployment must provide its own `ChallengeSender`, and the service refuses to start without a delivery method configured.

### Everything at once: Docker Compose

With Docker installed, two commands start PostgreSQL, the shortener, the gateway and the orchestrator API with its dashboard:

```bash
bash scripts/make-env.sh      # Windows: powershell -File scripts\make-env.ps1
docker compose up --build
```

Then open <http://localhost:8000> (the gateway) and <http://localhost:8090> (dashboard; the reviewer tokens are in `.env`). This is
for local runs only; what was checked, what was not, and how to stop and reset it are in [docs/SETUP.md](docs/SETUP.md) section 5a.

Optional monitoring (Prometheus and Grafana, with a first dashboard and six alert rules that only show in Prometheus):

```bash
docker compose -f compose.yaml -f compose.monitoring.yaml up -d
```

Grafana is at <http://localhost:3000> (user `admin`, password `GRAFANA_ADMIN_PASSWORD` in `.env`). The orchestrator API is not monitored,
and only one of the alert rules has been seen to fire; see SETUP section 5a.

## Test

```bash
./mvnw verify                               # about 732 Java tests across all modules
./mvnw -Pcoverage verify                    # the same, with JaCoCo coverage; fails if a module is under 80% of lines
./mvnw -DskipTests -Pstatic-analysis verify # SpotBugs with Find Security Bugs; fails on any unexplained finding
cd dashboard && npx ng test --watch=false   # 35 dashboard tests, including axe accessibility checks (needs Chrome)
```

### Continuous integration

`.github/workflows/ci.yml` runs on every push to `main` and every pull request: `./mvnw -Pcoverage verify` on JDK 21 (tests plus
JaCoCo coverage, currently 92.9% of lines, with a per-module floor of 80%), and, separately, the dashboard's production build and its
tests in headless Chrome (`npm run test:ci`, which includes the axe accessibility checks). A third job runs static analysis
(SpotBugs with Find Security Bugs) over every module; findings that were examined and accepted are listed with their reasons in
[spotbugs-exclude.xml](spotbugs-exclude.xml).
`.github/workflows/security.yml` scans every dependency for known, fixable HIGH and CRITICAL vulnerabilities on each push and pull
request and every Monday. `.github/workflows/codeql.yml` is a CodeQL static analysis that **only runs on a public repository**
(code scanning is not available on a private one). It did not run during development, so its results have not been reviewed.
`.github/dependabot.yml` is configured for Maven, npm and the workflows, with update pull requests currently switched off.

### Load test

[Gatling](https://gatling.io) drives a real shortener: it registers an account, creates links through the API, then fires
redirects (plus about 5% for unknown codes) while creating new links in parallel. It asserts that **95% of redirects take under
100 ms**, creations under 400 ms, and that no request fails.

```bash
scripts/run-load-test.sh                        # Windows: scripts\run-load-test.ps1
scripts/run-load-test.sh -DredirectRate=500 -DdurationSeconds=60
```

The script builds and starts the shortener on a throwaway in-memory database, waits for it to be healthy, runs the simulation,
stops the service, and exits non-zero if an assertion fails. The HTML report is under `load-tests/target/gatling/`. The
`Load test` workflow runs it weekly and on demand; it is not a merge gate because shared runners are noisy.

On this laptop, against the in-memory database, 7,128 requests at 200 redirects/s plus 10 creations/s had no failures, a redirect
95th percentile of 3 ms and a creation 95th percentile of 9 ms. That says the application path is cheap; it says nothing about
PostgreSQL, a network, or anywhere near 100 million users a day (see the limits below).

## Layout

| Path | Contents |
|------|----------|
| `orchestrator-core/` | Graph, state machine, engine, policy engine, audit log, metrics. No framework dependencies |
| `agents/` | Model provider interface and scripted provider, agents and prompts, sandbox workspace, codebase and impact analysis, the three scenario workflows and their replays |
| `cli/` | The command-line runner, console reviewer, report writer |
| `orchestrator-api/` | REST API over the orchestrator: start runs, watch them, approve, answer, stop, resume; run state kept in a database; its contract is in `orchestrator-api/specs/` |
| `gateway/` | The shortener's public edge: routing, token checks, rate limits, correlation ids, safe errors, and the shortener's own web page (`src/main/resources/web/`, served at `/app/`) |
| `dashboard/` | Angular dashboard: plan graph, approvals, questions, audit trail, reliability figures |
| `load-tests/` | Gatling simulation against a running shortener; opt-in (`-Pload-tests`), run through `scripts/run-load-test.*` |
| `.github/` | CI, security scan, CodeQL (public repositories only) and load-test workflows; dependency update settings |
| `Dockerfile`, `compose.yaml`, `compose.monitoring.yaml`, `docker/`, `monitoring/` | The local Docker Compose stack, and the optional Prometheus and Grafana layer with its dashboard and alert rules |
| `scripts/` | Run a scenario, run the load test, create the Compose `.env`, summarise coverage |
| `shortener-service/` | The product at its current version (v2) |
| `scenarios/baseline/` | The product frozen at v1: what greenfield builds and brownfield starts from |
| `specs/` | The API contract of the current version |

## Where to read more

- [docs/FINAL_SUMMARY.md](docs/FINAL_SUMMARY.md): what was delivered against the brief, what was not, the risks and trade-offs. Start here.
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): components, the orchestration model and control flow, the shortener and gateway, scale reasoning. One-page picture: [docs/architecture.svg](docs/architecture.svg).
- [docs/SETUP.md](docs/SETUP.md): prerequisites, how to build and run everything, configuration, troubleshooting.
- [docs/TESTING.md](docs/TESTING.md): the testing approach, what each layer proves, measured performance, what is not tested.
- [docs/SCENARIOS.md](docs/SCENARIOS.md): the three scenarios, and what is real versus replayed.
- [docs/DECISIONS.md](docs/DECISIONS.md): the agreed design choices and why.
- [docs/AI_USAGE_LOG.md](docs/AI_USAGE_LOG.md): where AI output was wrong and how it was caught.
- [docs/SUBMISSION.md](docs/SUBMISSION.md): a short cover note to send with the repository: what it is, the main caveats and where to start.

This repository was published as a single snapshot, without the commit-by-commit history. Pull request numbers and commit hashes
mentioned in the documents (for example "pull request 15" or `1b04ad0`) refer to the private repository where the work was done and
reviewed, and cannot be followed here.
- [CLAUDE.md](CLAUDE.md): the working rules AI assistants follow in this repository.

## Status and honest limits

Built and tested: the orchestrator core, policy engine, metrics, a separate workspace folder with rollback (not a security sandbox), codebase and impact analysis,
the shortener (v1 and v2), the three runnable scenarios, and the REST API and Angular dashboard over them.

Also built since: database-backed run state with resume after a crash, the gateway, a small web page for the shortener, tests that
also run against a real PostgreSQL, a Docker Compose stack for local runs, and optional Prometheus and Grafana monitoring.

Not built yet: a runbook, monitoring of the orchestrator, a live-LLM provider, passkeys, Cucumber
features, and a reviewed CodeQL analysis (its workflow runs only on a public repository and did not run during development; SpotBugs did). The agents replay recorded answers, so the demos show governance and control
flow, not a model inventing the code. Redirect latency was measured only against in-memory H2 on one laptop at 200 requests/s;
load on PostgreSQL (its functional tests do run on a real PostgreSQL in CI), a separate network, and the 1-billion-URL /
100-million-user scale have not been tested, so the scale targets are a design argument, not a result. The build-and-test and weekly load-test workflows passed on GitHub in the private repository where the
work was done. [docs/FINAL_SUMMARY.md](docs/FINAL_SUMMARY.md) lists every limitation in one place.

Dashboard and API limits: the dashboard polls once a second rather than streaming; access is by per-reviewer bearer token
(no login provider, no roles: every reviewer may approve anything); the tokens are not rotated or expired; the API has no rate
limiting beyond the cap on active runs; and it is served over plain HTTP, so it belongs behind TLS (the gateway's job) outside
a local machine. The dashboard was checked by automated tests and one manual run in a browser, not across browsers or screen readers.
