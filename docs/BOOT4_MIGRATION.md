# Spring Boot 4 migration

Written from the branch `spike-boot4`, merged into `main` as pull request 15 (commit 1b04ad0), after which CI on `main` passed. `main` is on Spring Boot 4.0.9 and no longer carries the three accepted advisories. Decisions are D54 to D57 in `DECISIONS.md`.

## Why

Three advisories were accepted in `.trivyignore.yaml` until 2026-12-31 (CVE-2026-47884, CVE-2026-47890, CVE-2026-47892). Each was checked against this code and none is reachable, but the exception expires. The fix is Spring Framework 7.0.9 or later. Spring Boot 3.5 is on Spring Framework 6.2, whose last release is 6.2.19, so Spring Boot 4 is the only supported route to a fixed version.

## What was done and checked

Spring Boot 3.5.16 to 4.0.9, Spring Cloud 2025.0.3 to 2025.1.4.

| Check | Result |
|---|---|
| Full Java suite (`./mvnw verify`), locally | **613 of 613 pass** (core 200, agents 122, cli 35, api 46, shortener 165, gateway 45) |
| SpotBugs with Find Security Bugs, locally | 0 bugs, 0 errors in every module |
| The three scenarios, `--auto-approve-for-demo`, on a Boot 4 sandbox | greenfield, brownfield and ambiguous all `SUCCEEDED`, hash chain verified (117, 108 and 127 audit entries); the sandbox parent pom is on 4.0.9 |
| Spring Framework / Tomcat in the built jars | 7.0.10 / 11.0.27 |
| CI on the draft pull request, commit 1800944, with `.trivyignore.yaml` empty | Java build and tests with coverage floor, SpotBugs, dashboard and the **dependency scan all passed**; CodeQL skipped (private repository) |

The scan is a Trivy scan of a CycloneDX bill of materials that Maven generates from what it resolves, failing on HIGH and CRITICAL findings that have a fix. Passing with no exceptions means none of the three advisories (nor any other fixable HIGH or CRITICAL one) is in the resolved tree. The job log does not print a component count, so I cannot state how many libraries it covered.

Checked after the merge, by hand on one Windows laptop:

| Check | Result |
|---|---|
| Gatling load test (`scripts/run-load-test.ps1`) against the Boot 4 shortener jar (Spring Framework 7.0.10, Tomcat 11.0.27, H2 2.4.240) | 7,091 requests at about 203 per second: 0 failures, redirect p95 4 ms, create p95 9 ms, p99 7 ms, max 49 ms. The Boot 3.5 run in `TESTING.md` was 7,129 requests, 0 failures, 4 ms, 9 ms, 7 ms, max 29 ms. The thresholds (redirect under 100 ms, create under 400 ms, no failures) pass |
| Dashboard against the Boot 4 orchestrator API, in the browser | Served by the API, token sign-in worked, the reliability panel loaded, a greenfield run started and showed its 10-step plan, the audit trail and a pending approval, and safe-stop from the UI cancelled the remaining steps with the reason recorded. **No approval was given**: the run was stopped, not approved |
| Persistence and resume on a real H2 file | Both migrations ran on a fresh file, the run was still `STOPPED` with its reason after restarting the API, the second start found nothing to migrate, and resuming through the API brought the run back to waiting for the same approval |

Checked on a real PostgreSQL (official `postgres:17` image, 17.11, in Docker Desktop on the same laptop, a throwaway container bound to localhost, removed afterwards):

| Check | Result |
|---|---|
| Orchestrator API: Flyway V1 then V2 | Both applied (`success = true`). PostgreSQL stores the three constraints as `= ANY (ARRAY[...])` |
| The constraints refuse bad values in PostgreSQL itself | An unknown status and an unknown scenario were rejected by `runs_status_known` and `runs_scenario_known`; a valid row was accepted |
| Orchestrator API: start a run, safe-stop, restart the API, resume, stop | State survived the restart (`STOPPED`), resume returned the run to waiting for the same approval, `resume_count` was 1 in the table, and 10 node rows and 3 artifact rows were stored. No warnings or errors in the logs. **No approval was given** |
| Shortener: Flyway V1 and V2, then Hibernate 7 `ddl-auto: validate` | Migrations applied and the service started, so the entity mapping matches the PostgreSQL schema |
| Shortener API over real HTTP | register 201, login 200, create 201, duplicate alias 409, redirect 302 to the original URL, unknown code 404, expired link 410, analytics for the owner (totals, by country, by day) and 401 without a token |
| What the shortener stored | The referrer was reduced to its host (`news.example.net`; the query string with a token was not kept), country counts were right, and passwords were bcrypt hashes |

That was a manual check. It has since been turned into automated tests that run in CI (pull request 17, DECISIONS D58): the existing journal, REST, resume and shortener tests, unchanged, against PostgreSQL 17 in Docker.

**Not verified:** the gateway on PostgreSQL (it has no database); the load test on PostgreSQL; PostgreSQL versions other than 17; more than one instance on one database; the dashboard's own approval and question screens beyond what the run reached; the scenarios through the dashboard to completion; and Linux and macOS.

**One warning to know about:** Flyway logs, on every start, that H2 2.4.240 is newer than the latest version it has verified (2.3.232). Nothing failed because of it. It is the same H2 that caused the constraint problem (D56), so a future Flyway or H2 change could surface something else; the journal tests and the constraint test would show it.

## What had to change

**Build**

- `pom.xml`: the two version properties. The pins that only existed to override Boot 3.5's older versions (PostgreSQL driver, Tomcat, Jackson BOM, Netty BOM) are gone, with their properties, because Boot 4 manages newer ones. The Bouncy Castle pin stays.
- `spring-boot-starter-flyway` replaces `flyway-core` in `shortener-service` and `orchestrator-api`. Boot 4 split auto-configuration into modules; with only `flyway-core` no migration ran and Hibernate failed validation with `missing table [login_challenges]`.
- `spotbugs-exclude.xml` named the Jackson 2 `ObjectMapper` as an injected collaborator; after the port SpotBugs reported the Jackson 3 type in `ReviewerAuthFilter` until the same exclusion was added for `tools.jackson.databind.ObjectMapper`.
- New test dependencies: `spring-boot-starter-webmvc-test` (api, shortener), `spring-boot-starter-webflux-test` (gateway), `spring-boot-resttestclient` and `spring-boot-restclient` (shortener).

**Main code**

- `SecurityConfig`: `EndpointRequest` moved to `org.springframework.boot.security.autoconfigure.actuate.web.servlet`.
- `GatewayErrorHandler`: `ErrorWebExceptionHandler` moved to `org.springframework.boot.webflux.error`.
- Jackson 3 (`tools.jackson.*`): the gateway `Problems`, and the `ObjectMapper` users in the shortener and orchestrator API (`SecurityConfig`, both `Problems`, `ReviewerAuthFilter`) plus seven test classes. These needed only an import change. Boot 4 no longer provides a Jackson 2 `ObjectMapper` bean (the `spring-boot-jackson2` bridge exists; it was tried and is not used).
- `orchestrator-core`'s audit log stays on Jackson 2 on purpose: its serialized bytes are what the hash chain covers. Both Jackson versions are therefore in the jars.

**Configuration**

- `spring.jackson.serialization.*` removed from both `application.yml` files. Those keys bind to Jackson 3's `SerializationFeature`, which no longer has `WRITE_DATES_AS_TIMESTAMPS`, and the application failed to start. Jackson 3 writes dates as text by default, so behaviour is the same and the date tests pass.

**Database**

- Migration `V2__check_constraints_as_any.sql` (see below).

**Tests**

- Moved packages for `AutoConfigureMockMvc`, `AutoConfigureWebTestClient` and `TestRestTemplate` (12 test classes), `@AutoConfigureTestRestTemplate` on `ManagementPortTest`, and one new test (`JdbcRunJournalTest`) that the database still refuses unknown values.

## The two findings that mattered

**1. H2 2.4.240 cannot evaluate `CHECK (col IN (...))` across connections.** Boot 4 manages H2 2.4.240. With it every insert into `runs` failed with `Check constraint invalid: "runs_status_known: "` and then `The database has been closed`. Pinning H2 to 2.3.232 made the tests pass, but that only hid it. A 40-line program against plain H2 (no Spring, no Flyway) reproduces it: a `CHECK` with an `IN` list of two or more values, or an `OR` chain of equalities which H2 rewrites to the same thing, fails on any connection other than the one that created the table. The connection options (`MODE`, `DATABASE_TO_LOWER` and so on) make no difference; `IN` with one value and `= ANY (ARRAY[...])` work; 2.3.232 works. It reproduces on an in-memory database; I did not test a file database. The fix is migration V2, which recreates the three constraints as `= ANY (ARRAY[...])` (valid on PostgreSQL too) and leaves V1 alone, since editing an applied migration changes its checksum. The constraints were checked to still reject bad values, and the new test fails 18 of 19 journal tests if V2 is removed. I have not reported this to the H2 project.

**2. A framework upgrade rewrites the brownfield baseline.** `shortener-service` is what the brownfield scenario changes, and the replay tests compare the live module with a frozen copy in `scenarios/baseline/shortener-service`. After the live pom and sources were edited, `agents` failed 29 tests with `No change agent is allowed to write 'shortener-service/pom.xml'`: the replay treats any difference as an agent-made change. The same edits are therefore applied to the baseline (9 files: the pom, `application.yml`, two main classes and five test classes). The sandbox pom is derived from the parent pom (`WorkspaceScaffold.singleModule`), so scenario sandboxes build on Boot 4 too, which the three scenario runs above confirm.

## What is left

1. ~~Read the scan.~~ Done: it passed without the exceptions (above).
2. ~~Run against PostgreSQL.~~ Done by hand (above), then automated in CI (pull request 17).
3. ~~Run the Gatling load test and the dashboard against a Boot 4 backend.~~ Done (above), on H2. The load test has not been run on PostgreSQL.
4. ~~Decide how it lands.~~ Merged as pull request 15.

## Risks

- Most automated tests run on H2; the same tests also run on PostgreSQL 17 in CI (pull request 17), but not under load and not on other PostgreSQL versions.
- Boot 4 is a new major line (4.0.9); expect more patch churn than on 3.5.
- The H2 problem is in the dependency, not in our code. V2 avoids it, but a future H2 change could surface something similar; the new constraint test and the journal tests would show it.
- If the scan is not clean by 2026-12-31 the exceptions must be re-justified, not silently extended.
