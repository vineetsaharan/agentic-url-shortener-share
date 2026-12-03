# Setup instructions

Everything here is written for Windows (PowerShell) and for Linux or macOS (bash); only Windows was tried. Commands are shown for both
where they differ. Sections 1 to 5 need no Docker, no database server and no API key: the defaults use a local file database and
recorded agent answers. Docker is needed only for section 5a (the whole stack in containers) and, optionally, for the tests that run
against a real PostgreSQL.

## 1. What you need

| Tool | Version | Needed for |
|------|---------|------------|
| JDK | **21** | everything. The Maven wrapper downloads Maven itself. |
| Docker | any recent Docker Desktop or engine | optional: the tests that run against a real PostgreSQL. Without it they are skipped on your machine; CI has it and fails if it is missing |
| Node.js | 22 or newer (built and tested on 24) | the dashboard only |
| Google Chrome | any recent | running the dashboard's tests only |
| Git | any | cloning |

Check the JDK first, because older Java versions fail in confusing ways:

```bash
java -version      # must report 21
```

If it reports something older, point `JAVA_HOME` at a JDK 21 and put its `bin` first on the path:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot'    # your path will differ
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
```
```bash
export JAVA_HOME=/path/to/jdk-21 && export PATH="$JAVA_HOME/bin:$PATH"
```

## 2. Get it and build it

```bash
git clone https://github.com/vineetsaharan/agentic-url-shortener-share.git
cd agentic-url-shortener-share
./mvnw verify          # Windows: .\mvnw.cmd verify
```

This compiles all six modules and runs about 740 tests; allow three to five minutes the first time, while dependencies download.
To build without tests: `./mvnw -DskipTests package`.

**On Windows, clone into a short folder** such as `C:\src`. The repository's own paths are up to 124 characters and the folders a
scenario run creates under `runs/` reach about 180, while Windows stops at 260 characters in total. Cloning into a deeply nested folder
(a 160-character one was tried) fails with `error: unable to create file ...: Filename too long`, and leaves an empty checkout. If you
must use a long folder, run `git config --global core.longpaths true` and enable long paths in Windows first; that was not tried.

## 3. Run a scenario from the command line

This is the quickest way to see the orchestrator work. You are the reviewer: the run pauses and asks you.

```bash
scripts/run-scenario.sh greenfield       # Windows: scripts\run-scenario.cmd greenfield
scripts/run-scenario.sh brownfield
scripts/run-scenario.sh ambiguous
```

At a prompt: `a` approves, `r` rejects with a reason the agent receives, `v 1` shows a proposed file, `s` stops the run. If input ends,
the run stops; it never approves or answers by default. Answer after the prompt appears: lines typed earlier, for example during a
build, are ignored. Answers therefore cannot be piped in. For an unattended demonstration add `--auto-approve-for-demo`; every approval
is then filed under the name `demo-auto-reviewer` and the report says it is not human review.

| Option | Meaning |
|--------|---------|
| `--auto-approve-for-demo` | Approve everything automatically, labelled as demo mode |
| `--request "<text>"` | The request for the `ambiguous` scenario (default: "Make login more secure") |
| `--skip-build` | Skip the sandbox Maven build (development only; recorded in the evidence) |
| `--approval-timeout <minutes>` | How long to wait for a person before the run safe-stops |
| `--repo <dir>`, `--runs-dir <dir>` | Where `scenarios/baseline` is, and where run folders are written |

Each run leaves a folder under `runs/<id>/`: `workspace/` (the project that was built), `audit.jsonl`, `artifacts/` (documents and
records), `snapshots/` (copies taken before a step changes the workspace, so that a rollback can restore it), and `report.md`. The
three scenarios take about 50 to 95 seconds each, mostly Maven (the sandbox build also runs the PostgreSQL tests when Docker is
available). Committed examples of the reports are in
[docs/samples](samples).

## 4. Run the orchestrator API and dashboard

The same runs, driven from a browser.

```bash
./mvnw -DskipTests package
cd dashboard && npm ci && npx ng build && cd ..
```

Create at least one reviewer token. The reviewer's name is whatever follows `ORCHESTRATOR_REVIEWERS_`; the value is a secret of at
least 16 characters that only that person knows. The service refuses to start with none.

```powershell
$env:ORCHESTRATOR_REVIEWERS_ALICE = '<at least 16 random characters>'
$env:ORCHESTRATOR_DASHBOARDDIRECTORY = 'dashboard/dist/dashboard/browser'
java -jar orchestrator-api/target/orchestrator-api-0.1.0-SNAPSHOT.jar
```
```bash
export ORCHESTRATOR_REVIEWERS_ALICE='<at least 16 random characters>'
export ORCHESTRATOR_DASHBOARDDIRECTORY=dashboard/dist/dashboard/browser
java -jar orchestrator-api/target/orchestrator-api-0.1.0-SNAPSHOT.jar
```

Open <http://localhost:8090>, sign in with that token, and start a scenario. Run it from the repository root, or set
`ORCHESTRATOR_REPOSITORY`. For dashboard development use `npx ng serve` in `dashboard/` (it proxies `/api` to port 8090).

Run state is kept in a database so runs survive a restart. The default is a local H2 file at `data/orchestrator`. For PostgreSQL set
`ORCHESTRATOR_DB_URL` (for example `jdbc:postgresql://localhost:5432/orchestrator`), `ORCHESTRATOR_DB_USER` and
`ORCHESTRATOR_DB_PASSWORD`; the schema is created by Flyway on start-up. Use one service per database. A run that was in progress when
the service stopped shows as `INTERRUPTED`, and a safe-stopped one as `STOPPED`; continue either with
`POST /api/runs/{id}/resume` (the dashboard has no button for this yet).

| Variable | Default | Meaning |
|----------|---------|---------|
| `ORCHESTRATOR_REVIEWERS_<NAME>` | none, required | One per reviewer: that person's access token |
| `ORCHESTRATOR_PORT` | 8090 | Listening port |
| `ORCHESTRATOR_REPOSITORY` | `.` | The folder that holds `scenarios/baseline` |
| `ORCHESTRATOR_RUNS_DIR` | `runs` | Where run folders are written |
| `ORCHESTRATOR_DASHBOARDDIRECTORY` | none | Built dashboard to serve at `/` |
| `ORCHESTRATOR_DB_URL`, `_USER`, `_PASSWORD` | local H2 file | Run database |

## 5. Run the shortener, with and without the gateway

The shortener alone (port 8080, management on 8081):

```bash
java -Duser.timezone=UTC -jar shortener-service/target/shortener-service-0.1.0-SNAPSHOT.jar
```

With no signing secret set it generates a random one per process, so tokens stop working after a restart. That is fine for a quick
look and wrong for anything shared. Sign-in codes (the second step for risky sign-ins) are written to the log by default; that is for
local development only, and a real deployment must supply its own `ChallengeSender`.

With the gateway in front (recommended; this is how it is meant to be run). Both services need the **same** secret, and the
shortener must build its links from the gateway's address:

```powershell
$env:SHORTENER_JWT_SECRET = '<at least 32 random characters>'
$env:SHORTENER_BASE_URL = 'http://localhost:8000'
java -Duser.timezone=UTC -jar shortener-service/target/shortener-service-0.1.0-SNAPSHOT.jar
# in a second terminal, with the same SHORTENER_JWT_SECRET set:
java -jar gateway/target/gateway-0.1.0-SNAPSHOT.jar
```
```bash
export SHORTENER_JWT_SECRET='<at least 32 random characters>'
export SHORTENER_BASE_URL=http://localhost:8000
java -Duser.timezone=UTC -jar shortener-service/target/shortener-service-0.1.0-SNAPSHOT.jar &
java -jar gateway/target/gateway-0.1.0-SNAPSHOT.jar
```

Use `http://localhost:8000` for everything and keep 8080 unreachable from outside the machine. Try it:

```bash
curl -i -X POST http://localhost:8000/urls -H 'Content-Type: application/json' \
     -d '{"long_url":"https://example.com/a/very/long/path","custom_alias":"demo-link"}'
curl -i http://localhost:8000/demo-link        # 302 with a Location header
curl -i http://localhost:8000/urls             # 401: managing links needs a token
```

In Windows PowerShell, `curl` is an alias for a different command: type `curl.exe`, and quote the JSON as
`'{\"long_url\":\"https://example.com/a\",\"custom_alias\":\"demo-link\"}'`. Git Bash accepts the lines above as they are.

**Checked:** these steps were followed on a fresh clone of the repository (Windows 11, JDK 21.0.12, Node 24, Docker
Desktop 29.9.2), cloned into a short folder, with empty Maven and Maven-wrapper folders so that everything was downloaded again:

- `./mvnw verify`: 2 minutes 55 seconds, 818 downloads (167 MB), **728 tests passed, none skipped** (the PostgreSQL ones ran, because
  Docker was available), and all six jars were built. One test was added afterwards.
- Each scenario in `--auto-approve-for-demo` mode finished `SUCCEEDED` with a verified chain: greenfield 124 audit entries in 49 seconds,
  brownfield 109 in 93, ambiguous 128 in 94. With no input at the approval prompt a run is safe-stopped (exit status 1, result `STOPPED`)
  and nothing is approved. The report labels demo approvals as not human review.
- The dashboard built from `npm ci` and `ng build`; the orchestrator API served it, refused a request without a token, and started a run
  that waited at its first approval, and stopped it; the shortener ran alone and behind the gateway, and the three `curl.exe` commands
  above, with the PowerShell quoting given, returned 201, 302 and 401.
- Section 5a: `make-env` and `docker compose up --build` gave four healthy services, and through the gateway a link was created and
  followed, the page and the dashboard were served, and a brownfield run waited at its approval. It was run under a different project
  name and different ports so that it did not touch another stack on the same machine, which is the one change from the written command.

What the check does not say: Linux and macOS were not tried; the Docker layer cache and npm's download cache were warm, so the container
build time (about 45 seconds) and the dashboard build time are not clean-machine times; cloning into a deeply nested folder failed (see
section 2). An earlier attempt failed in `scripts/run-scenario.cmd` and was fixed (AI usage log entry 43).

| Variable | Default | Meaning |
|----------|---------|---------|
| `SHORTENER_JWT_SECRET` | random per process | Token signing key, 32+ characters. **Required by the gateway**, and the same on both |
| `SHORTENER_BASE_URL` | `http://localhost:8080` | Prefix of the short links it returns; set to the gateway's address |
| `SHORTENER_DB_URL`, `_USER`, `_PASSWORD` | local H2 file at `data/shortener` | Shortener database (PostgreSQL URL for anything real) |
| `SHORTENER_MANAGEMENT_PORT` | 8081 | Health and Prometheus metrics |
| `SHORTENER_URL` | `http://localhost:8080` | (gateway) where the shortener is |
| `GATEWAY_PORT`, `GATEWAY_MANAGEMENT_PORT` | 8000, 8100 | (gateway) listening ports |
| `GATEWAY_TRUST_FORWARDED_FOR` | false | Set true only behind exactly one trusted proxy that appends to `X-Forwarded-For` |
| `GATEWAY_COUNTRY_SOURCE_HEADER` | empty | Header a trusted CDN sets with the visitor's country, for example `CF-IPCountry` |

Rate limits, timeouts and the other gateway settings are in [gateway/src/main/resources/application.yml](../gateway/src/main/resources/application.yml).

## 5a. Run everything with Docker Compose

One command starts PostgreSQL, the shortener, the gateway in front of it, and the orchestrator API with its dashboard. You need Docker
(Docker Desktop on Windows or macOS, or the engine on Linux) and nothing else: Maven and Node run inside the image build.

```bash
bash scripts/make-env.sh      # Windows: powershell -File scripts\make-env.ps1
docker compose up --build
```

The first command writes `.env` with random secrets (it is ignored by Git, never overwrites an existing file and prints nothing
secret). The second builds three images, which takes a few minutes the first time, then starts the stack.

| Where | What |
|-------|------|
| <http://localhost:8000> | The gateway, the only way into the shortener. It leads to **the shortener's web page** (`/app/`): shorten a link, sign in, see your links and their click counts. The API (`/auth/...`, `/urls`) and the short links themselves are behind the same address |
| <http://localhost:8090> | The orchestrator API and dashboard. Sign in with `ORCHESTRATOR_TOKEN_ALICE` or `ORCHESTRATOR_TOKEN_BOB` from `.env` |

Only those two ports are published, and only on `127.0.0.1`. The shortener's own port, the management ports (health and metrics) and
PostgreSQL stay inside the Compose network. The services run as a non-root user with a read-only file system and no extra capabilities.

- **See what is happening:** `docker compose ps`, `docker compose logs -f shortener`. One-time sign-in codes (the risk-based login) are
  written to the shortener's log, because this is a local stack: `docker compose logs shortener`.
- **Stop it, keep the data:** `docker compose down`. **Wipe everything, including the databases and run history:** `docker compose down -v`.
- **Rebuild after changing code:** `docker compose up --build`.
- **Different ports:** set `GATEWAY_PORT` or `ORCHESTRATOR_PORT` in `.env`.

What the orchestrator container can and cannot do: it starts runs, waits at the approval gates and resumes after a restart, as on your
machine. A run that reaches a build step is expected to run Maven inside the container, downloading Maven and the libraries once (kept in
a volume afterwards). **That has not been tried.** Those builds should skip the PostgreSQL tests, because the container has no Docker of
its own and the `CI` variable is not set; that too is expected from how the tests decide, not something seen.

**Checked:** on Windows 11 with Docker Desktop 29.9.2: the stack came up healthy; register, login, create, duplicate
alias (409), redirect (302), unknown code (404), analytics and the 401 without a token all worked through the gateway on PostgreSQL; the
dashboard was served; all three scenarios reached their first approval or question without being approved; a run survived a restart of
the orchestrator container (marked interrupted, then resumed to the same gate); and data survived `down` and `up`. **Not checked:** a run
carried all the way through its approvals and build inside the container, Linux and macOS, and anything under load.

**Limits:** this is for local runs. One database user is shared by both services, the secrets sit in a local `.env`, the sign-in codes
are logged, and the images were not scanned or signed.

### Monitoring (optional): Prometheus and Grafana

A second Compose file adds them to the running stack; it is separate so that the base stack never needs a Grafana password.

```bash
docker compose -f compose.yaml -f compose.monitoring.yaml up -d
```

| Where | What |
|-------|------|
| <http://localhost:3000> | Grafana. User `admin`, password `GRAFANA_ADMIN_PASSWORD` from `.env`. The dashboard "URL shortener: overview" is already loaded |
| <http://localhost:9090> | Prometheus: *Status > Targets* shows what is scraped, *Alerts* shows the rules and which are firing |

Prometheus scrapes the shortener and the gateway on their management ports (inside the Compose network). It does **not** scrape the
orchestrator API: that service has no Prometheus endpoint, only the JSON one at `/api/metrics`. The first download is large (the Grafana
image is about 1.8 GB). Both ports are published on `127.0.0.1` only, and the images are pinned by digest.

The dashboard shows targets up, redirects per second, redirect p95 against the 100 ms target, the gateway's 5xx share, redirect latency
(p50, p95, p99), gateway traffic by status, links created and clicks recorded, the click queue and its drops, the database pool, the JVM
heap, and the gateway's p95. Six alert rules are defined in [monitoring/prometheus/alerts.yml](../monitoring/prometheus/alerts.yml):
a service cannot be scraped, redirect p95 over 100 ms, more than 1% 5xx at the gateway, click events dropped, click events failing, and the
click queue over 80% full. **They only show in Prometheus:** no receiver (Alertmanager, chat, email) is configured, so nothing is sent.

**Checked:** with the same stack as above. All 17 dashboard queries returned data against live traffic; Grafana loaded
the data source and the dashboard from the files, refused anonymous and wrong-password access, and answered a query through its own data
source; the dashboard was opened in a browser and its panels showed the traffic. **`TargetDown` was seen firing** 92 seconds after
stopping the shortener and clearing after it came back, and **`GatewayServerErrors` was seen going pending** while the gateway returned
502s. **Not checked:** the other four rules have been syntax-checked with `promtool` but never triggered, so they are unproven;
nothing was measured under load; Linux and macOS.

**One thing Grafana needs differently:** its root file system is not read-only like the other services', because with a read-only root its
Prometheus data source plugin fails to start (the log says it registered; the API says "Plugin not registered"). It is still non-root
with every capability dropped.

## 6. Run the tests

```bash
./mvnw verify                                  # all Java tests (about 740)
./mvnw -DskipTests -Pstatic-analysis verify    # static analysis; reports are in <module>/target/spotbugsXml.xml
cd dashboard && npm ci && npm run test:ci      # 35 dashboard tests incl. axe accessibility checks; needs Chrome
scripts/run-load-test.sh                       # Windows: scripts\run-load-test.ps1; Gatling against a real shortener
```

To measure Java test coverage as CI does, add `-Pcoverage` (`./mvnw -Pcoverage verify`); it fails if any module drops below 80% of
lines. Open `<module>/target/site/jacoco/index.html` for the report, or run `scripts/coverage-summary.sh` (bash) for a table.

[TESTING.md](TESTING.md) explains what each layer proves. The load test starts its own shortener on a throwaway in-memory database
and exits non-zero if redirect p95 reaches 100 ms.

## 7. When something goes wrong

| Symptom | Likely cause and fix |
|---------|----------------------|
| `invalid target release: 21` or `UnsupportedClassVersionError` | The default `java` is older than 21. Set `JAVA_HOME` as in section 1. |
| The orchestrator API exits at start-up complaining about reviewers | No `ORCHESTRATOR_REVIEWERS_<NAME>` is set, on purpose. |
| The gateway exits at start-up complaining about `SHORTENER_JWT_SECRET` | It must be set to the shortener's secret, 32 or more characters. |
| Every request through the gateway to a protected route is 401 | The two services have different `SHORTENER_JWT_SECRET` values, or the shortener was started without one (it then invents its own). |
| Short links come back pointing at port 8080 | `SHORTENER_BASE_URL` is not set to the gateway's address. |
| `Port 8080 was already in use` | Another process holds the port; stop it, or set `SERVER_PORT`/the variables above. |
| A scenario stops with "interrupted" or "no input" | Input ended while it waited for you. Run it in a terminal, or add `--auto-approve-for-demo`. |
| A resumed run is refused | The message says why: a failed audit-log check, or a step that may have changed the workspace was interrupted. Start a new run. |
| Dashboard tests cannot start a browser | Chrome is not installed or not on the path. |
| The first build is slow | Maven and the dashboard download dependencies once. |
