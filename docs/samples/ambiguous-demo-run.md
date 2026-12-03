> Sample output of `scripts/run-scenario ambiguous --auto-approve-for-demo`. Approvals and answers in this sample were granted automatically in demo mode and are not human review.

# Run report: ambiguous-20261025-012442

| | |
|---|---|
| Result | **SUCCEEDED** |
| Started | 2026-10-25T01:24:42.828443300Z |
| Duration | 1 min 24 s |

## Plan and outcome

| Step | What | High-impact | Final state | Attempts |
|---|---|---|---|---|
| analyze-request | Score how specific the request is | no | SUCCEEDED | 1 |
| clarify | Ask a person the questions that decide the plan | no | SUCCEEDED | 1 |
| decide-plan | Decide the plan and extend the workflow with it | yes | SUCCEEDED | 1 |
| baseline-check | Build and test the system before touching it | no | SUCCEEDED | 1 |
| impact-analysis | Find what the change touches and what it must not | no | SUCCEEDED | 1 |
| change-design | Design the smallest sufficient change | yes | SUCCEEDED | 1 |
| contract-update | Update the API contract first | no | SUCCEEDED | 1 |
| impl-schema | Schema migration for the change | no | SUCCEEDED | 1 |
| test-update | Add tests; keep every existing test | no | SUCCEEDED | 1 |
| impl-auth-risk | Implement the change in the affected feature | yes | SUCCEEDED | 1 |
| apply-changes | Apply the change to the existing code | no | SUCCEEDED | 1 |
| regression-build | Build and run every test, old and new | no | SUCCEEDED | 1 |
| docs-update | Summarise what changed for operators | no | SUCCEEDED | 1 |
| release-readiness | Evidence-based release assessment | yes | SUCCEEDED | 1 |

## Decisions made while the run was in progress

- **Questions at clarify were answered by demo-auto-answerer**:
  - threat: account takeover from an unfamiliar device
  - passwordless: not now
  - delivery: email
  - friction: only when the sign-in looks risky
  > **Warning:** these answers were supplied automatically in demo mode. They are not a person's decision.
- **The plan grew at decide-plan** because: the decision is a change to the existing sign-in: add the brownfield change plan (decided from resolved-requirement@1,plan-proposal@1,change-spec@1). Steps added, each shown to the approver first:
  - + baseline-check after [decide-plan]: Build and test the system before touching it
  - + impact-analysis after [decide-plan]: Find what the change touches and what it must not
  - + change-design [high-impact] after [impact-analysis, decide-plan]: Design the smallest sufficient change
  - + contract-update after [change-design]: Update the API contract first
  - + impl-schema after [change-design]: Schema migration for the change
  - + impl-auth-risk [high-impact] after [contract-update, impl-schema]: Implement the change in the affected feature
  - + test-update after [contract-update]: Add tests; keep every existing test
  - + apply-changes after [baseline-check, test-update, impl-schema, impl-auth-risk, contract-update]: Apply the change to the existing code
  - + regression-build after [apply-changes]: Build and run every test, old and new
  - + docs-update after [apply-changes, change-design]: Summarise what changed for operators
  - + release-readiness [high-impact] after [regression-build, docs-update]: Evidence-based release assessment

## Human oversight

| Step | Decision | By | Comment |
|---|---|---|---|
| decide-plan | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| change-design | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| impl-schema | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| contract-update | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| test-update | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| impl-auth-risk | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| release-readiness | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |

> **Warning:** some approvals above were granted automatically in demo mode. They are not human review.

## Guardrails and policy findings

| Step | Outcome | Gate | Detail |
|---|---|---|---|
| impl-schema | escalated to a human | policy | [CHG-001] artifact 'shortener-service/src/main/resources/db/migration/V2__risk_based_login.sql' touches a sensitive area ('db/migration') and needs human approval |
| contract-update | escalated to a human | policy | [CHG-001] artifact 'specs/shortener-api.yaml' touches a sensitive area ('specs/') and needs human approval |
| test-update | escalated to a human | policy | [CHG-001] artifact 'shortener-service/src/test/java/io/github/vineetsaharan/shortener/auth/RiskBasedLoginApiTest.java' touches a sensitive area ('/auth/') and needs human approval (and 1 more like it) |
| impl-auth-risk | escalated to a human | policy | [CHG-001] artifact 'shortener-service/src/main/java/io/github/vineetsaharan/shortener/auth/AuthController.java' touches a sensitive area ('/auth/') and needs human approval (and 18 more like it) |

## Artifacts

Documents and records (each is written to `artifacts/` in the run folder):

| Artifact | Version | Produced by | Step | Content hash | Inputs |
|---|---|---|---|---|---|
| `ambiguity-report` | 1 | ambiguity-analyzer | analyze-request | bac96e1412f7 | 1 |
| `api-contract` | 1 | human | intake | 91864716340b | 0 |
| `baseline-manifest` | 1 | orchestrator | intake | 0fc6dbefc707 | 0 |
| `baseline-report` | 1 | build-runner | baseline-check | 10161c58f035 | 1 |
| `build-report` | 1 | build-runner | regression-build | 9846202b8529 | 1 |
| `change-design` | 1 | architect-change | change-design | 9a6a691f0f4d | 3 |
| `change-manifest` | 1 | orchestrator | apply-changes | 185a9060a557 | 29 |
| `change-request` | 1 | human | intake | ce19ec12a26b | 0 |
| `change-spec` | 1 | planner | decide-plan | 8d812f9d6c7a | 2 |
| `clarifications` | 1 | clarifier | clarify | 50ba7f47cbf7 | 2 |
| `docs/change-release-readiness.md` | 1 | release-manager-change | release-readiness | d7242a5c5d90 | 4 |
| `docs/change-summary.md` | 1 | doc-writer-change | docs-update | 1a5cf41cb9a2 | 3 |
| `docs/change-test-plan.md` | 1 | test-engineer-change | test-update | 671d532974b4 | 4 |
| `impact-report` | 1 | impact-analyzer | impact-analysis | 42ca289ea674 | 3 |
| `plan-proposal` | 1 | planner | decide-plan | dc9e4a93753b | 2 |
| `resolved-requirement` | 1 | planner | decide-plan | aba72a68a631 | 2 |
| `specs/shortener-api.yaml` | 1 | contract-editor | contract-update | 728072a74c2e | 2 |

Generated source, test and configuration files (listed with hashes in `assembly-manifest`):

| Produced by | Files |
|---|---|
| implementer-risk (impl-auth-risk) | 21 |
| implementer-schema (impl-schema) | 1 |
| test-engineer-change (test-update) | 4 |

## Reliability

- Success rate: 100% (1 of 1 finished runs)
- Node executions: 14, attempts: 14, failed attempts: 0
- Retries: 0 (rate 0%), rollbacks: 0, fallbacks: 0, safe-stops: 0
- Mean time to recovery: n/a (nothing failed and recovered)
- End-to-end latency: 1 min 24 s; excluding time waiting for humans: 1 min 24 s
- Time spent waiting for approvals: 0.2 s

## Audit trail

- Entries: 127
- Hash chain: verified
- Head hash: `6eef8bcda0798e73d4fabdbf92ac838b86a158f6d11c7e7f84f05f37aa4225bf`

Store the head hash somewhere the run's operator cannot edit; it is what makes truncation of the log's end detectable.
