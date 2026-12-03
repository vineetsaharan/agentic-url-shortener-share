# Final engineering summary

## 1. What was asked, and what this is

The brief: build a URL shortener from scratch, but treat the *way it is built* as the thing being assessed. Show an agentic
orchestration layer that takes a requirement through design, implementation, testing, documentation and release readiness with
explicit dependencies, human approval, bounded retries, rollback, safe-stop, an audit trail and reliability metrics, and show it on
three kinds of work: greenfield, brownfield and ambiguous.

What exists is a working, runnable system in two layers.

- **A governed workflow engine** with agents that act inside declared limits and people who approve, answer and stop. It runs the
  three scenarios end to end, keeps a tamper-evident audit log, resumes after a crash, and is driven from a console, a REST API or an
  Angular dashboard.
- **The URL shortener it builds and changes**, which is also a real service: it creates links with custom aliases and expiry,
  redirects with a 302, counts clicks by day and country, has accounts with risk-based step-up sign-in, and sits behind a gateway
  that checks tokens, limits abuse and hides internals. It has a small web page of its own (paste a long address, get a short link, see
  your links and their click counts; D65), served by the gateway, and the whole stack runs locally with Docker Compose (D62).

The one thing to know before reading anything else: **the agents replay recorded answers; they are not a live language model.**
The engine, policy checks, impact analysis, builds, audit log and metrics are real, and the code the agents "write" is the actual
product. What is demonstrated is how agents are *governed*, not how well a model codes. Section 5 explains why, and what it costs.

## 2. Plan and rationale

The work was ordered by what the assessment rewards. The orchestrator was built first and given most of the effort (it is the
"critical differentiator"); the shortener was written in advance with an AI coding assistant (section 7), not produced by an agent
during a run, as the stable subject the agents work on, so the quality of the product never depends on a model's luck.

| Step | What | Why in this order |
|------|------|-------------------|
| 1 | Engine core: graph, state machine, gates, retries, rollback, safe-stop, approvals, audit chain, metrics, policy rules | Everything else is a client of it |
| 2 | The shortener v1, then agents and the greenfield scenario that reproduces it | Proves the engine on real work with real builds |
| 3 | Conditional steps, questions to a person, plan growth; shortener v2 (risk-based sign-in); brownfield and ambiguous scenarios | The non-linear behaviour the brief asks for, on a change that is realistic and security-relevant |
| 4 | REST API with per-reviewer tokens, Angular dashboard, CI, load test | Oversight a person can actually use; evidence that it keeps working |
| 5 | Persisted run state and resume; the gateway | Production concerns: surviving a crash, and a safe public edge |
| 6 | This documentation | Last, so it describes what exists |

The decisions behind each step, with the alternatives rejected, are D1 to D42 in [DECISIONS.md](DECISIONS.md).

## 3. Delivered against the brief

| Brief item | Delivered | Where to look |
|------------|-----------|---------------|
| Working prototype, runnable end to end | Yes. Followed on a fresh clone with empty caches (Windows 11, JDK 21): the build (728 tests, none skipped; twelve were added afterwards), all three scenarios, the API and dashboard, the shortener alone and behind the gateway, and the Docker Compose stack all ran as written. Linux and macOS were not tried | [SETUP.md](SETUP.md); `scripts/run-scenario` |
| Architecture overview | Yes | [ARCHITECTURE.md](ARCHITECTURE.md) |
| Three scenarios, each showing decomposition, orchestration, validation | Yes | [SCENARIOS.md](SCENARIOS.md), [samples](samples) |
| Setup instructions | Yes | [SETUP.md](SETUP.md) |
| Testing approach, limitations, trade-offs | Yes | [TESTING.md](TESTING.md), this document |
| Explicit dependency graph, entry and exit gates | Yes | Engine; `WorkflowGraph`, `Gate` |
| Sequential and parallel paths with synchronisation | Yes | Greenfield's four parallel tracks and join |
| Cross-stage context and decision lineage | Yes | Versioned artifact store; every artifact cites its exact inputs |
| Human approval for high-impact actions | Yes | Approvals, questions; identity from the token |
| Bounded retries, fallback, rollback, safe-stop | Yes | Engine tests; section 3 of ARCHITECTURE.md |
| Policy guardrails for security, compliance, change control | Yes | Eight rules |
| Audit-grade observability and traceability | Yes | Hash-chained log, verified on open and in the dashboard |
| Reliability metrics: success rate, retries, rollbacks, MTTR, latency | Yes | Computed from the audit log; shown in reports and dashboard |
| **Re-plan when upstream outputs change** | **Partly** | Plan *growth* under approval is used by the ambiguous scenario. Invalidating finished downstream work when an upstream output changes (`outputChanged`) is built and engine-tested but no scenario or screen triggers it |
| Production-quality code, schemas, tests, docs | Yes, for the shortener and orchestrator | 740 Java tests and 35 dashboard tests |
| Risks, trade-offs, assumptions, limitations | Yes | Below |

### The original shortener requirements

| Requirement | Status |
|-------------|--------|
| Shorten a URL; custom alias; expiry | Done, with validation, 409 on a taken alias, 410 on an expired link |
| Redirect, with minimal delay | Done: 302; in-process cache. **Measured** redirect p95 of 4 ms on one laptop against in-memory H2 (threshold 100 ms) |
| Analytics: click counts and geographic data | Done: totals, by day, by country. Country comes from a header the trusted edge sets; without a trusted source it is "unknown" |
| Logging | Done: structured JSON with a correlation id on every line. No log table, deliberately: application logs go to a log system, click events are product data |
| User authentication and account management | Done: registration, login, short-lived tokens, lock-out, risk-based step-up. No password reset, no account deletion |
| Unique short codes | Done: a bijective scramble of a database counter; a unique constraint as the backstop |
| 99.99% availability; 1 billion links; 100 million daily users | **Argued, not shown.** Design choices favour availability (analytics off the redirect path, cache, stateless service), and the arithmetic is in ARCHITECTURE.md section 8. Nothing here was run at that scale or on more than one instance |

## 4. Planned in the decisions log but not built

The early decisions named some tooling that was never built. They are listed here so the log and the repository do not disagree.

| Decision | Planned | State |
|----------|---------|-------|
| D3 | A live Claude provider next to the scripted one | **Not built** |
| D6 | PostgreSQL via Docker Compose as the primary database | The code and migrations are plain SQL and run on H2 in PostgreSQL mode. **The existing tests also run against a real PostgreSQL 17 in Docker, in CI (DECISIONS D58, `docs/TESTING.md`); both services were also run on 17.11 by hand (`docs/BOOT4_MIGRATION.md`).** A Compose file now runs the whole stack on PostgreSQL (D62, `docs/SETUP.md` section 5a); there is still no load test on PostgreSQL |
| D9 | Passkeys / WebAuthn as a stretch goal | **Not built** |
| D10 | Cucumber BDD tests | **Not built.** The tests are named as behaviours, but there are no Gherkin features |
| D11 | JaCoCo coverage, CodeQL, dependency vulnerability scanning, container build | **Coverage: built.** CI measures it (92.9% of lines across the six Java modules) and fails below 80% per module. **Dependency scan: built** (Trivy, every push and weekly); it works from the dependency tree Maven resolves, and on the versions the project started with it reports 68 fixable findings (55 HIGH, 13 CRITICAL) across Spring Boot, Spring Framework, Spring Security, Tomcat, the PostgreSQL driver and others. Newer patch releases cleared all but three, which are fixed only in Spring Framework 7 and are accepted with a written reason and an expiry date (below). Nobody had checked the original versions. **Static analysis: built** (SpotBugs with Find Security Bugs, as its own CI job; its first run reported 188 findings, 82 were fixed and 106 accepted one by one with a reason). **CodeQL: did not run during development**, because code scanning is not available on a private repository; it first ran at publication, and its five findings were reviewed (TESTING section 2c). **Container build: built for local runs only** (a Dockerfile and a Compose stack, D62): CI does not build the images, and they are not scanned or signed. No SonarQube-style service |
| D12 | Grafana dashboard and a runbook | **Dashboard and alert rules built (D63, optional monitoring in the Compose stack); the runbook is not.** One dashboard (11 panels) and six Prometheus alert rules for the shortener and the gateway; only `TargetDown` was seen firing, the other five are unproven, and nothing is sent anywhere. The orchestrator is not monitored (no Prometheus endpoint). Prometheus endpoints, JSON logs and correlation ids exist |

## 5. Risks, trade-offs and how each was handled

| Risk or trade-off | Choice | Consequence |
|-------------------|--------|-------------|
| A live model is slow, costly and non-deterministic, which makes governance hard to test | Agents replay recorded answers behind a `ModelProvider` interface | Runs are repeatable and free, and the tests are exact. But the demos prove control flow and governance, not model quality. Plugging in a live model is where the next real risks (cost, prompt injection, drift) begin |
| Agents could do harm if trusted | They propose; the engine stores. Grants limit what each may write. Policy rules inspect every output. Humans approve what matters | More ceremony per step; approvals are the bottleneck by design |
| Approvals could be forged | Reviewer identity comes from a per-person token, never from a request body | No roles: every reviewer can approve anything. Tokens are not rotated or expired. Real deployments need an identity provider and roles |
| A crash mid-run | Journal in a database plus a hash-chained audit file; resume is a person's decision and refuses when it would be a guess | A run interrupted inside a workspace-changing step cannot be resumed (start again). After a resume, a rollback has nothing to restore. One service per database |
| 302 vs 301 | 302 | Every redirect reaches the service, which is what keeps expiry and counting honest, at the price of no browser caching |
| Analytics vs redirect speed | Analytics are queued in memory and may be dropped under pressure or lost on a crash | Counts can undercount; redirects never wait. Availability over consistency, as the brief asks |
| Rate limiting without a shared store | In-memory token buckets per gateway instance | Simple and fast; the effective limit is multiplied by the number of instances |
| Trusting headers | The gateway drops client-supplied country and forwarded-address claims | Needs the shortener's own port to stay private; a direct caller could still set the country |
| Dashboard transport | Polling once a second | Robust behind any proxy; not instant, and not efficient at scale |
| The audit log is a file | Chain verified on open; each write flushed | Truncating the tail is not detectable unless the head hash is stored elsewhere. That storage is not built |

## 6. Assumptions

- Ten redirects per active user per day, and a peak of three times the average, for the capacity arithmetic.
- About 500 bytes of storage per link.
- A trusted CDN or load balancer in front of the gateway supplies the visitor's country, and appends to `X-Forwarded-For` if that is trusted.
- Exactly one orchestrator service per run database.
- The people approving have read what they approve. The system shows them the exact outputs and added steps; it cannot make them read.
- The reviewer tokens are kept secret by their owners, and the environment they live in is trusted.

## 7. How AI was used, and how it was held to account

An AI coding assistant wrote most of this repository, working from specifications (the OpenAPI contracts come first) under written rules in
[CLAUDE.md](../CLAUDE.md): contract before code, a test with every behaviour change, the full build before saying done, no secrets in
files, and an honest note whenever its output was wrong. Two assistant sessions worked in the same repository, coordinated through
commits and messages, and a person decided the direction at each fork (what to build, which stack, which scope, what to merge).

[AI_USAGE_LOG.md](AI_USAGE_LOG.md) records more than 50 occasions where the assistant's output was wrong or needed correcting, how each was caught
and what fixed it. They are the most honest evidence of the validation practice, and the pattern is worth stating: the mistakes were
mostly *plausible-looking and tested-by-nothing*. Tests that did not test their name, an overload chosen silently by the compiler, a
race that passed locally, a spoofable header that no test had thought to try. They were caught by running the real thing, reading the
failure instead of theorising, checking CI before calling a push clean, and breaking the code on purpose to see the tests fail.

## 8. Limitations, in one place

1. Agents replay recorded answers; no live model. (Section 1.) So a different requirement cannot be built: the three scenarios are
   fixed. `--request` changes the text that is scored for vagueness, but the questions and the one supported change are still the
   prepared login-security ones.
2. Scale and availability targets are an argument, not a result: one machine, one instance, in-memory database, 200 requests per second.
3. PostgreSQL is covered by the functional tests in CI (version 17 only), not under load. The Compose stack and the monitoring were checked by hand on one machine, not by CI; there is no runbook, no alert receiver and no monitoring of the orchestrator.
4. No Cucumber features and no penetration test. Static analysis is pattern matching only (SpotBugs with Find Security Bugs, whose rule set dates from April 2025), and CodeQL ran only at publication (TESTING section 2c). Reviewing it turned up two path-check flaws that neither tool had reported, so expect that others remain. The dependency scan covers known, fixable HIGH and CRITICAL advisories only, and coverage is measured for the Java modules, not the dashboard.
5. Merge checks are a convention, not enforced: no branch protection is configured.
6. The weekly load-test workflow passed on GitHub in the private repository where the work was done; its figures there were not analysed.
7. Mid-run invalidation of finished work is built but not exercised by any scenario; the dashboard has no resume button.
8. Reviewers have no roles; tokens are long-lived; the orchestrator API is plain HTTP (the gateway's TLS job does not cover it).
9. Click events queued at a crash are lost; a rollback does not survive a resume; resume is refused inside workspace-changing steps.
10. Rate limits are per instance; there is no circuit breaker; passkeys and a durable click log are not built.
11. Accessibility was checked by automated rules in one browser, not by people or screen readers.
12. Generated code is not isolated. It is built and tested in a separate folder, with the same operating-system access as the program
    that runs it. This must be fixed before a live model writes code.
13. At the console, lines typed before a prompt are ignored, but characters typed early without Enter stay on the line and are part
    of what the person then enters.

**A finding that was acted on:** Spring Boot 3.5 and Spring Framework 6.2 appeared to be out of open-source support (their last releases
were from June 2026), and three CRITICAL Spring Framework advisories had a fix only in Spring Framework 7, that is Spring Boot 4. They
were first accepted in `.trivyignore.yaml` until 2026-12-31 after being checked against the code (none of the affected features is used;
that judgement was the assistant's, made by searching the sources). The durable fix, the Boot 4 migration, has since been merged
(pull request 15; `docs/BOOT4_MIGRATION.md`, DECISIONS D54 to D57). All tests and the three scenarios pass on it, the exceptions are
gone, and CI's dependency scan passes on `main` without them. The existing tests now also run on a real PostgreSQL 17 in CI.

## 9. What I would do next, in order

0. ~~Plan the Spring Boot 4 migration.~~ Done and merged (pull request 15).
1. ~~Put PostgreSQL into the automated checks.~~ Done (D58): the existing tests also run on PostgreSQL 17 in CI. A Compose file for local runs now exists (D62); what remains is the load test on PostgreSQL.
2. Turn on branch protection, enable Dependabot alerts, and have the security checks reviewed by someone other than their author.
3. A live `ModelProvider` with a cost cap and the same gates, then run the three scenarios against it and keep the recordings as regression fixtures.
4. ~~Grafana dashboards and alert rules on the metrics that already exist.~~ Done for the shortener and the gateway (D63). What remains: a runbook written from the failure modes in ARCHITECTURE.md, an alert receiver, a Prometheus endpoint for the orchestrator, and triggering the five alert rules that have only been syntax-checked.
5. A resume button in the dashboard; a heartbeat so two orchestrators can share a database; the audit head hash stored outside the run folder.
6. Redis behind the rate limiter and the redirect cache; a durable log for click events; a circuit breaker in the gateway.
7. An identity provider and roles for reviewers; passkeys for shortener users.

## 10. A five-minute tour for a reviewer

1. `scripts/run-scenario.sh ambiguous` (Windows: `.cmd`). Answer the four questions, read the eleven added steps before approving them, then open `runs/<id>/report.md`.
2. Look at the plan table and the "Human oversight" section of that report: who decided what, and which artifacts each step was derived from.
3. Safe-stop a run through the API, change one character in its `runs/<id>/audit.jsonl`, and try to resume it: it is refused because the audit log no longer verifies. Put the character back and it resumes.
4. Start the API and dashboard ([SETUP.md](SETUP.md) section 4); start a run, stop it halfway, restart the service, and resume it.
5. Read the last entries of [AI_USAGE_LOG.md](AI_USAGE_LOG.md) for what went wrong most recently and how it was found.
6. The product itself: with the stack running ([SETUP.md](SETUP.md) section 5a, or the gateway in section 5), open <http://localhost:8000>.
   Shorten a link, create an account, press Refresh and see its click count. Sign in again from another browser profile to meet the
   one-time-code step (the code is in the shortener's log).
