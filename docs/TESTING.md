# Testing approach

The aim is that every claim in [ARCHITECTURE.md](ARCHITECTURE.md) has a test that would fail if the claim stopped being true, and
that the tests say, in their names, what the system is supposed to do. This document says what is tested, how, what the tests prove,
and, as importantly, what they do not.

## 1. At a glance

| Module | Tests | What they cover |
|--------|------:|-----------------|
| `orchestrator-core` | 204 | Graph validation, state machine, engine (retries, fallback, rollback, safe-stop, approvals, questions, plan growth, resume), policy rules, audit chain, artifact store, metrics, run journal |
| `agents` | 124 | Agent grants, scripted provider, workspace sandbox, codebase and impact analysis, the three scenario workflows end to end with a stubbed build, the dependency allowlist |
| `cli` | 38 | The shared runner, console reviewer, reports, and crash-and-resume of real scenarios |
| `orchestrator-api` | 86 | REST API against the real engine, authentication, resume and restart, the JDBC journal; 39 of these are the same tests again on a real PostgreSQL |
| `shortener-service` | 233 | The product's HTTP API, code generation, caching, analytics, accounts, password policy, risk-based sign-in; 68 of these are the same tests again on a real PostgreSQL |
| `gateway` | 55 | Routing, token checks, rate limits, trusted headers, failure behaviour, and serving the shortener's web page (the page is also used by hand in a browser; there is no automated browser test of it) |
| `dashboard` | 35 | Components and the API client, including automated accessibility checks |
| **Total** | **775** | plus the Gatling load test, which is a gate with its own thresholds |

Counts are what the build reports at the time of writing. Run `./mvnw verify` for the current figure.

## 2. How the tests are layered

**Unit tests** cover rules that have no framework in them: the node state machine, every policy rule, the token bucket, the risk
engine, password policy, base-62 encoding and the scramble, URL validation, the metrics calculation. They are fast and exact, and
they are where edge cases live (a clock that moves backwards, an `@` in an artifact name, an alias at the length limit).

**Engine tests** run the real engine on small graphs built in the test, with actions that fail, hang, block or crash on cue. The
engine's behaviour under failure is the product here, so these tests are written as scenarios: an agent that fails twice then
succeeds; one that always fails (rollback, then halt); a critical policy finding mid-run (safe-stop, nothing else starts); an approval
that is rejected with a comment (the comment reaches the next attempt); an approval that arrives just as a stop does (the original bug
here was that it waited out the whole timeout; there is a regression test); and a stop that is held half-way, after its flag is set and
before it has cancelled anything, while a running node unwinds (the run's report used to be taken in that gap and showed the node still
running; the stop is held by an audit-log wrapper so the order is forced, not left to timing; DECISIONS D66).

**Integration tests** start the real Spring application and call it over HTTP with `MockMvc` or `WebTestClient`: the shortener's
API, the orchestrator's API (with people played by the test, using real tokens), and the gateway (in front of a small in-process
fake of the shortener that records exactly what reached it).

**Scenario tests** run the three scenarios through the real engine with the recorded agents. The Maven build of the generated code is
stubbed in these tests, because running Maven inside a test is slow and adds nothing here. The real Maven build happens when you run a
scenario from `scripts/run-scenario`, and its output (134 tests before the brownfield change, 165 after) is in the sample reports.
Two guard tests keep the frozen v1 baseline honest: greenfield must reproduce it exactly, and brownfield must turn it into the live
tree exactly.

**Crash tests** simulate a process dying. They freeze what a dead process would have left behind (the journal and a copy of the run
folder) while a node is mid-flight or waiting for a person, then resume on a second engine that shares no memory with the first. The
scenario-level versions kill real greenfield, brownfield and ambiguous runs at the final approval and resume them.

**Browser-level checks** are automated component tests in headless Chrome, with `axe-core` run over the rendered dashboard.

**Load test.** Gatling drives a real shortener with an open workload (arrivals per second, not a fixed crowd, so a slowing service does
not slow its own test): it registers an account, creates links through the API, then fires redirects (about 5% for unknown codes) while
creating more. It fails the build if redirect p95 is not under 100 ms, create p95 is not under 400 ms, or any request fails.

**PostgreSQL tests.** The suites above run on H2 in PostgreSQL mode, which accepts some SQL that PostgreSQL does not and the other way
round. So the existing tests are also run, unchanged, against a real PostgreSQL 17 in Docker (Testcontainers):

- `JdbcRunJournalPostgresTest` runs all the journal tests; `RunApiPostgresTest` and `RunResumeApiPostgresTest` run the orchestrator's REST
  and resume tests; `UrlApiPostgresTest`, `AuthApiPostgresTest`, `AnalyticsApiPostgresTest`, `RiskBasedLoginApiPostgresTest` and
  `ShortenerApplicationPostgresTest` run the shortener's. Each is a subclass of the H2 test that changes only where the datasource points,
  so the two can never drift apart. Hibernate's `ddl-auto: validate` runs against the schema Flyway built in PostgreSQL.
- One container is shared by the whole test run and every test class gets a database of its own. The image is pinned by digest, as the
  third-party actions are pinned by commit; Testcontainers also starts its small `ryuk` helper container, which removes the database
  container when the tests end.
- **When Docker is missing** the PostgreSQL tests are skipped on a developer machine and **fail when the `CI` variable is set**, so a
  pipeline that cannot reach Docker cannot pass by quietly not running them. Both behaviours were seen by stopping Docker, for the
  orchestrator's copy of the condition; the shortener has an identical copy that was not separately exercised.
- A guard test in each family checks that it really ran on PostgreSQL, because a subclass wrongly pointed at H2 would pass everything and
  prove nothing.
- The tests failed with PostgreSQL's own errors when a migration used a type PostgreSQL does not have. I did not manage to build a case
  that H2 accepts and PostgreSQL rejects, so that the claim "this finds what H2 hides" has been seen only in the reverse direction.
- They add about 108 tests and about a minute to a full local build (2:30 to 3:49 with coverage), and the scenarios' sandbox builds run
  them too (each of the three scenarios takes about a minute longer).

## 2a. Coverage

CI runs the Java build with JaCoCo (`./mvnw -Pcoverage verify`), prints a per-module table in the job summary, keeps the HTML reports as
a build artifact for 14 days, and **fails the build if any module drops below 80% of lines**. Measured when this was added:

| Module | Lines | Branches |
|--------|------:|---------:|
| `orchestrator-core` | 94.3% | 85.8% |
| `agents` | 93.9% | 85.1% |
| `shortener-service` | 94.0% | 85.3% |
| `gateway` | 93.0% | 82.0% |
| `cli` | 89.1% | 79.1% |
| `orchestrator-api` | 88.7% | 76.9% |
| **All six** | **92.9%** | **83.6%** |

How to read these:

- **The 80% floor is a tripwire, not a target.** It is set about eight points below the weakest module so that a real drop (a new
  feature shipped without tests) fails the build while ordinary changes do not. It was checked to fail: demanding 99% on one module
  failed it with the rule named.
- **Coverage measures lines that ran, not behaviour that was checked.** A test that calls code and asserts nothing counts in full. It
  is a good detector of untested code and a poor measure of how good the tests are, which is why section 4 (breaking the code on
  purpose) exists as well.
- **The weakest spots are error paths:** the gateway's error handler (68% of its lines), the orchestrator API's service class (85%),
  the workspace and build runner (85%). That is where a bug would hide.
- **The dashboard's coverage is not measured.** Only the Java modules are.

To run it locally: `./mvnw -Pcoverage verify`, then open `<module>/target/site/jacoco/index.html`, or run
`scripts/coverage-summary.sh` for the table. The agent is attached through the test JVM's environment instead of the usual
`argLine` setting, because `shortener-service/pom.xml` is compared byte for byte by the brownfield replay tests and cannot be edited
to read it (DECISIONS D44).

## 2b. Static analysis

CI also runs **SpotBugs with the Find Security Bugs plugin** over the compiled production code of every module
(`./mvnw -Pstatic-analysis verify`, a separate job from the tests). It works on a private repository and needs no service. The build
fails on any finding of Medium priority or higher that is not listed, with a reason, in [spotbugs-exclude.xml](../spotbugs-exclude.xml).
It was checked to fail by planting three defects (a command built from a variable, a class that hands out its mutable list, an MD5
hash): all three were reported and the build failed. All six modules were confirmed to be analysed.

**What the first run found.** 188 findings at its most sensitive setting. They were triaged one by one, not silenced in bulk:

| Outcome | Findings | What |
|---------|---------:|------|
| **Fixed** | 82 | 36 collection fields (72 findings, each field is reported twice) in records that claim to be immutable but handed out the list or map they were given (across `RunReport`, `ReliabilityMetrics`, `ImpactReport`, `CodebaseModel`, the API's response records and the reviewer-token map); `equalsIgnoreCase` in the console reviewer, which treats the Unicode long s as the stop command `s`; default-locale case conversion in three places; `executor.submit` ignoring the result in two places, where an unexpected error would vanish; an unread field; two identical `switch` arms |
| **Accepted, with a reason** | 106 | 33 injected collaborators flagged as "exposing internal representation"; informational markers (endpoints and header reads); and patterns each examined in the class where they occur |

The accepted ones are the part to read critically. Each entry in `spotbugs-exclude.xml` names the classes it covers, so the same
pattern in new code is still reported, and says why it is safe. The ones worth a second look:

- **Possible regex denial of service in the secrets rule.** Rather than reason about it, `NoSecretsRuleSpeedTest` feeds megabyte-sized
  hostile inputs to every pattern and requires each to finish in seconds. All finish in well under one second.
- **Command injection in the build runner.** The command is the Maven wrapper with fixed arguments in a folder the program creates. The
  real risk is what the build then executes, which is agent-written code, and that is **not isolated**: the "sandbox" is a separate
  folder, and the build runs with the same operating-system access as the program that started it, much of that code unread by a person.
  The rule that sends any change to the build file to a person narrows the risk but does not remove it. It is accepted only because
  today the agents' output is prepared in advance (FINAL_SUMMARY, limitations).
- **CRLF injection in log lines.** Safe only because every service writes structured JSON logs, where a newline is escaped. If logging
  is switched to plain text this exception stops being valid, and the file says so.
- **The shortener's own sources.** Nothing in `shortener-service` was changed: those sources are compared with the frozen v1 baseline by
  the brownfield replay tests, so a change would have to be made in both places. One real but harmless finding there (two response maps
  not copied) is deferred for that reason and recorded as a deferral, not as safe.
- **The 18 endpoint markers.** They ask a person to confirm each endpoint is protected. That was done against the code: all ten
  orchestrator endpoints are under `/api/`, and the eight shortener endpoints match its security rules and the API contract. That
  review said the reviewer filter covered `/api/` in full, which was **wrong**: it compared the raw address, so `/%61pi/runs` was
  answered without a token (section 2c; fixed).

What this does and does not show: it is a static check of this repository's own code for known bug and weakness patterns. It does not
replace CodeQL (section 2c), has no knowledge of the application's logic, and passes code that is wrong in ways no pattern
describes.

### 2c. CodeQL, first run on 2026-12-03

CodeQL runs only on a public repository, so it first ran when this one was published. It reported five findings:

| Finding | Judgement, from reading the code |
|---------|----------------------------------|
| `java/spring-disabled-csrf-protection`, twice, shortener | Accepted: no cookies or sessions; a caller must send a token, which a browser does not add by itself |
| `java/log-injection`, twice, orchestrator | Accepted: logs are structured JSON, where a newline is escaped |
| `java/user-controlled-bypass`, reviewer token check | The reported line is an ordinary token check |

Reading around the last one found two real flaws that no tool had reported. Both compared the raw request path while the router
matches the decoded one. The orchestrator answered reads such as `/%61pi/runs` without a token (writes were still refused, because
they need the reviewer's name), and the gateway gave `/%61uth/login` the general rate limit instead of the sign-in limit. Both were
reproduced against running servers, fixed by matching the path the way the router does, covered by tests that failed first, and
tried again against running servers. The five findings are still listed as open on GitHub.

## 3. What the tests prove about the things people worry about

| Concern | How it is checked |
|---------|-------------------|
| Agents cannot approve or store anything themselves | Engine tests: output is stored only after gates and approval; an approval request that is never answered stops the run; there is no default approval |
| An approver cannot be impersonated | API test: a body claiming `approver: mallory` is filed under the authenticated reviewer; every endpoint refuses a missing, wrong or non-bearer token |
| The audit log cannot be quietly edited | Tests edit an entry, delete one from the middle, reorder entries and add a garbage line; each is detected, and a tampered log cannot be reopened for appending; resuming a run whose log was edited is refused |
| A secret cannot reach the record | The no-secrets rule is critical: an agent that emits a credential stops the run |
| Scope creep in a change is caught | The brownfield gate blocks a proposed file outside the impact analysis' scope |
| Nothing broke in a change | The regression gate blocks release unless the after-build ran at least as many tests as the before-build, and the before-build was green |
| A forged token is refused | Gateway tests: expired, wrong-secret, wrong-issuer, `alg: none`, malformed and non-bearer tokens are all 401 at the edge, and never reach the shortener |
| A client cannot forge its country or its place in a rate-limit queue | Gateway tests: `X-Country-Code` from a client is dropped; extra entries in `X-Forwarded-For` buy no extra budget |
| Brute-forcing sign-in is limited | Gateway test: with a burst of two, the third rapid sign-in is a 429 and the redirect budget is untouched (with the default burst of five it was the sixth in a manual run through the real services); the shortener's own lock-out is tested separately |
| Failures reveal nothing | Gateway tests: a dead or slow shortener gives a 502 or 504 problem body containing no address, exception text or stack |
| A redirect never waits on analytics | Click recorder tests: a full queue drops and counts events instead of blocking the caller, and a failing write is counted without stopping the worker |
| An expired link is never served | Resolver and API tests, including from the cache |
| Codes never collide | A million consecutive ids give a million distinct codes; two instances sharing one sequence never hand out the same id; the unique constraint is tested at the database level too |
| A crashed run resumes correctly | Engine and scenario crash tests (section 2); a finished node's attempt count stays at 1, the interrupted one becomes 2 |
| Resuming is refused when it would be a guess | Tests for an edited audit log, plan growth that cannot be reproduced, and a workspace-changing step interrupted part-way |
| The dashboard is accessible | `axe-core` runs over the rendered application shell and run detail in CI |

## 4. Were the tests able to fail?

A test that has never been seen to fail proves little. Where it mattered, this was checked by breaking the code on purpose:

- Removing the line that restores finished nodes on resume failed two of the eight engine resume tests (the "no repeated work" count and the plan-growth replay).
- Removing the gateway's removal of a client-supplied `X-Country-Code` failed both tests written for it.
- Running the load test with an impossible threshold (redirect p95 under 1 ms) made the build fail with the assertion named in the message.

Each change was put back and the tests re-run. The cases where a test was wrong rather than the code are recorded in
[AI_USAGE_LOG.md](AI_USAGE_LOG.md), which also lists the bugs the tests found.

## 5. Validating AI-generated work

The agents' own output is checked the same way as a colleague's: by the gates, policy rules and approvals at run time, and by the
tests above. The AI assistant that wrote much of this repository is held to the same standard, and the working rules are in
[CLAUDE.md](../CLAUDE.md): contract first, a test with every behaviour change, the full build before saying something is done, and a
log entry whenever its output was wrong. That log has more than 50 entries. Typical ones: a test that would have failed earlier than the
assertion it claimed to check; a generic method that compiled into the wrong overload and crashed the error handler; a timing race in
an existing test that only a slower CI machine exposed; and a security hole (a spoofable country header) found while writing the
documentation, not by any test, and then closed with one.

## 6. Continuous integration

On every push to `main` and every pull request, GitHub Actions runs `./mvnw verify` on JDK 21 (compile, unit and integration tests,
package) and, separately, the dashboard's production build and its tests in headless Chrome. The intent (DECISIONS D27) is that both
gate a merge. **They do not enforce it:** no branch protection was configured (while the repository was private it needed a paid
GitHub plan), so passing CI was a convention and not a lock. The load test is scheduled weekly and runnable on
demand, and is deliberately not a merge check, because shared runners are noisy and a flaky timing check teaches people to ignore CI.
Dependabot proposed dependency updates weekly during development; they were merged in groups, with CI checked on `main` after each
group, and those that CI or review showed to be unsafe were not merged. Its update pull requests are now switched off
(`.github/dependabot.yml`), so versions will age unless they are switched back on; the dependency scan below still runs.

Three more things run in CI beyond the tests (DECISIONS D44 to D52):

- **Coverage** (section 2a), with the 80% per-module floor failing the build.
- **Static analysis** (section 2b), SpotBugs with Find Security Bugs, as its own job.
- **A dependency vulnerability scan** (Trivy, in `.github/workflows/security.yml`) on every push and pull request and every Monday,
  because advisories are published about code that has not changed. It fails on HIGH and CRITICAL findings that have a fixed version.
  Its first run, which read the pom files, reported five advisories: two authentication-bypass advisories in Spring Boot 3.5.0's actuator
  (CVE-2026-22731, CVE-2026-22733) and three in the PostgreSQL driver 42.7.5 (CVE-2025-49146, CVE-2026-42198, CVE-2026-54291). That was
  an undercount: Trivy had logged that it could not determine some versions, because they come from Spring Boot's imported list. The scan
  now reads a bill of materials built by Maven's own resolution (checked to contain 88 of the 89 libraries in the shortener jar, the
  exception being Boot's packaging tool). To show it can fail, the old versions were restored on a throwaway branch and the new scan
  failed with **68 findings (55 HIGH, 13 CRITICAL)**, including Spring Framework, Spring Security, Tomcat and Bouncy Castle. The
  versions chosen at the start of the project had never been checked against advisories. Boot moved to 3.5.16 and the driver to 42.7.14 (pinned in the parent pom, because Boot's own
  list still manages an older driver than the scan accepts), and the full build, scenario replays included, passed on the new versions.
  Whether those advisories were *exploitable* here was not assessed. What is true: none of the services configures health groups or
  uses CloudFoundry endpoints, and the shortener and gateway keep the actuator on a separate management port (the orchestrator API
  does not, it serves `health` on its main port). They were fixed because fixing is cheaper than arguing.

  Even on Boot 3.5.16 the corrected scan still reported 20 findings (11 HIGH, 9 CRITICAL). Jackson, Netty, Tomcat and Bouncy Castle each
  had a newer patch release, and those are pinned in the parent pom. Three CRITICAL Spring Framework 6.2.19 advisories (CVE-2026-47884,
  -47890, -47892) are fixed only in Spring Framework 7, i.e. Spring Boot 4. They were checked against the code (no view rendering, no
  server-sent events, no functional WebFlux endpoints), judged unreachable, and are accepted in `.trivyignore.yaml` with the reason and an
  expiry date of 2026-12-31, after which the scan fails again. That judgement was made by searching the sources and should be confirmed by
  a person. The durable fix is the Boot 4 migration (DECISIONS D49, D50), since merged (pull request 15; D54 to D57,
  `docs/BOOT4_MIGRATION.md`), which removed the exceptions. CI's dependency scan passed (commit 1800944 on the branch, and on `main` after the merge) with an empty
  `.trivyignore.yaml`, which means it found no fixable HIGH or CRITICAL advisory in the resolved dependencies.

One lesson from running it: CI caught a timing race in an existing test (it read the audit log the instant the API answered, before the
engine had written the entry) that had passed on every local run. It is fixed, and it is the reason a push is not called clean until its
GitHub run is green.

## 7. Measured performance, with its limits

Gatling run on one Windows laptop, over loopback, against the shortener on an in-memory H2 database, at about 200 requests per second
for 30 seconds (7,129 requests):

| | Result | Threshold |
|---|---|---|
| Failures | 0 | 0 |
| Redirect p95 | 4 ms | under 100 ms |
| Create p95 | 9 ms | under 400 ms |
| Overall p99 / max | 7 ms / 29 ms | |

The same run after the move to Spring Boot 4.0.9 (same laptop, 7,091 requests, about 203 per second): 0 failures,
redirect p95 4 ms, create p95 9 ms, p99 7 ms, max 49 ms. The thresholds pass. One run each; a 20 ms difference in the maximum of a
single 30-second run is not evidence of a change in either direction (`docs/BOOT4_MIGRATION.md`).

This shows the application code on the redirect path is cheap. It does **not** show anything about PostgreSQL, a real network, more
than one instance, a cold cache, or the target of roughly 11,600 requests per second on average and about 35,000 at peak. The
scale targets are an argued design (ARCHITECTURE.md section 8), not a measured result.

## 8. What is not tested

- **PostgreSQL under load, and other PostgreSQL versions.** The functional tests run on H2 and, in CI, again on a real PostgreSQL 17
  (section 2). The load test has been run only against H2, and PostgreSQL 16 or 18 have not been tried. The Compose stack (`docs/SETUP.md` section 5a) runs on PostgreSQL 17 and was checked by hand, not by a test.
- **More than one instance** of anything: shared rate limits, two orchestrators on one database, cache coherence.
- **A live language model.** The agents replay recorded answers, so tests cover how the system governs agents, not how well a model
  performs. A live provider is not built.
- **Real browsers other than headless Chrome, and real screen readers.** Automated accessibility checks catch a subset of problems.
- **Failure of the disk or the audit file's writer mid-write.** Opening a log with a torn last line is refused rather than repaired.
- **CodeQL during development.** Code scanning is not available on a private repository, so it first ran at publication (section
  2c). Its findings were read once; its configuration has not been tuned.
- **Security testing beyond what is listed.** No penetration test has been done. The dependency scan (section 6) finds *known, fixable*
  HIGH and CRITICAL advisories in declared dependencies; it says nothing about flaws in this repository's own code.
- **Load figures from GitHub's runners.** The weekly load-test workflow passed in the private repository where the work was done,
  which says the thresholds held there. The numbers quoted in section 7 are from local runs; the runners' figures were not analysed.
- **Mid-run invalidation** (`outputChanged`) is covered by engine tests only; no scenario triggers it.
