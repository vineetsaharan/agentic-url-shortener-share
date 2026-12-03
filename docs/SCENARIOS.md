# The three scenarios

Each scenario starts from a requirement and ends in a reviewed, tested, documented change, run by the same engine under the same
governance. Each shows how the work is decomposed, how it is orchestrated, and how it is validated. All three use real code and
real Maven builds; only the agents' answers are replayed (see "What is real" at the end).

Run any of them with `scripts/run-scenario.sh <greenfield|brownfield|ambiguous>` (`.cmd` on Windows). Without
`--auto-approve-for-demo` you are the reviewer.

---

## 1. Greenfield: build the URL shortener

**Requirement:** the assessment brief (create, alias, expiry, redirect, analytics, accounts, scale and availability goals).

**Decomposition (10 steps)**
```
requirements ─▶ design [approval] ─┬▶ impl-core ──────────┐
                                   ├▶ impl-analytics ─────┤
                                   ├▶ impl-auth [approval]┤▶ assemble ─┬▶ build-and-test ─┐
                                   └▶ test-design ────────┘            └▶ docs ───────────┴▶ release-readiness [approval]
```
**Orchestration:** four implementation tracks run in parallel and join; every agent may write only inside its own grant; every
output passes the policy gate before it is stored.

**Validation:** the generated code is assembled into a sandbox and built and tested with Maven (134 tests). A failing build rolls
the workspace back and halts the run. The release assessment is composed from the real build report and refuses to claim
readiness without it.

**Evidence:** [sample report](samples/greenfield-demo-run.md)

---

## 2. Brownfield: add risk-based step-up login to the existing system

**Requirement:** "Add risk-based step-up authentication to the existing login." The system already exists and has 134 passing tests.

**Decomposition (12 steps)**
```
baseline-check ────────────────────────────────────────────────────┐   (proves the starting point is green)
change-intake ─▶ impact-analysis ─▶ change-design [approval] ─┬▶ contract-update ─┬▶ impl-auth-risk [approval] ─┐
                                                              └▶ impl-schema ─────┴▶ test-update ───────────────┤
                                                                                                                  ▼
                       apply-changes ─▶ regression-build ─▶ docs-update ─▶ release-readiness [approval]
```
**What makes it brownfield**
- **Codebase reasoning.** The impact-analysis step parses the real Java source (JavaParser), builds a model of types, dependencies,
  endpoints, entities and tables, and works out where the change lands: the `auth` feature, two endpoints, the `users` table, the
  configuration class, and which code elsewhere depends on it (`UrlController`, `AnalyticsController` through `CurrentUser`). It
  also finds that the URL and analytics API tests are affected, because they sign in through the login endpoint via a helper, while
  unrelated unit tests are not.
- **A scope that is enforced.** The report ends with machine-readable scope lines. Every later change step is held to them by a
  gate; touching `url/` or `pom.xml`, for example, is blocked as scope creep.
- **Contract first.** The API contract is updated and approved before the code, and the code cites the updated contract as its input.
- **Proving nothing broke.** The baseline is built and tested before the change and again after. The release is blocked unless the
  after is clean and ran at least as many tests as the before.
- **Minimal change.** Only files that differ are produced: 19 added, 9 modified, 41 of 50 existing files untouched.

**Validation:** 134 tests before, 165 after (31 added), none dropped. A build that breaks after the change rolls the workspace
back to the working baseline; a baseline that is already broken stops the change before it starts.

**Evidence:** [sample report](samples/brownfield-demo-run.md)

---

## 3. Ambiguous: "Make login more secure"

**Requirement:** a request too vague to build. The plan is not known at the start.

**Decomposition:** only three steps exist at first.
```
analyze-request ─▶ clarify (only if vague; asks a person) ─▶ decide-plan [approval] ─▶ ...the plan grows
```
**Orchestration (the non-linear parts)**
- **Conditional path.** `analyze-request` scores the request with readable rules (a quality word with no target, no named mechanism,
  no measurable criterion, very short). At 50 or more, a person is asked; below that, `clarify` is *skipped* and planning starts
  from the request as written. "Add risk-based step-up authentication to the existing login" scores 15 and is not interrupted.
- **Questions to a person.** Four questions with options and the reason each matters (threat, friction, delivery channel,
  passwordless). Invalid answers are refused; no answer safe-stops the run; nothing is guessed. The answers are recorded under the
  person's name as decision lineage.
- **A plan that grows under approval.** `decide-plan` maps the answers to a decision. If it is the supported change, the whole
  brownfield plan (11 steps) is *added to the running workflow*, but only after the person has seen the exact steps and approved.
  A rejected plan changes nothing. Answers the system has no recorded plan for (for example a second step on every sign-in, or
  passkeys) add a single step that hands the problem back to a person, rather than automating a guess.

**Validation:** the same as the brownfield scenario once the plan has grown, plus the audit log shows why: which answers, who gave
them, and which artifacts the new steps were decided from.

**Evidence:** [sample report](samples/ambiguous-demo-run.md)

---

## What is real, and what is replayed

| Real | Replayed |
|------|----------|
| The workflow engine: dependency graph, parallel paths and joins, gates, retries, rollback, safe-stop, approvals, plan extension, conditional steps, questions to a person | The words and code the agents return. They come from recorded answers; the code is the actual product (v1 for greenfield, the v1-to-v2 difference for brownfield) |
| Policy guardrails run on every output, including a block on leaked secrets | The questions the clarifier asks |
| The impact analysis of the existing code | |
| Maven building and testing what was produced, in a sandbox | |
| The audit log, its hash chain, and the metrics derived from it | |
| The release assessments, composed from the actual reports | |

A live model provider would slot in behind the same interface; it is not built. Replaying makes runs repeatable and free, and keeps
the focus on governance, which is what is being demonstrated.
