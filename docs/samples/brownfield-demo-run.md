> Sample output of `scripts/run-scenario brownfield --auto-approve-for-demo`. Approvals and answers in this sample were granted automatically in demo mode and are not human review.

# Run report: brownfield-20261025-012308

| | |
|---|---|
| Result | **SUCCEEDED** |
| Started | 2026-10-25T01:23:08.933551500Z |
| Duration | 1 min 21 s |

## Plan and outcome

| Step | What | High-impact | Final state | Attempts |
|---|---|---|---|---|
| change-intake | Normalise the change and what must keep working | no | SUCCEEDED | 1 |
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

## Human oversight

| Step | Decision | By | Comment |
|---|---|---|---|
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
| `api-contract` | 1 | human | intake | 91864716340b | 0 |
| `baseline-manifest` | 1 | orchestrator | intake | 0fc6dbefc707 | 0 |
| `baseline-report` | 1 | build-runner | baseline-check | 66b8c8679f07 | 1 |
| `build-report` | 1 | build-runner | regression-build | b18adb2cd9e3 | 1 |
| `change-design` | 1 | architect-change | change-design | 9a6a691f0f4d | 3 |
| `change-manifest` | 1 | orchestrator | apply-changes | 185a9060a557 | 29 |
| `change-request` | 1 | human | intake | 46c107764d57 | 0 |
| `change-spec` | 1 | change-analyst | change-intake | 845b9390e138 | 2 |
| `docs/change-release-readiness.md` | 1 | release-manager-change | release-readiness | d7242a5c5d90 | 4 |
| `docs/change-summary.md` | 1 | doc-writer-change | docs-update | 1a5cf41cb9a2 | 3 |
| `docs/change-test-plan.md` | 1 | test-engineer-change | test-update | 671d532974b4 | 4 |
| `impact-report` | 1 | impact-analyzer | impact-analysis | 68089314e9f0 | 3 |
| `specs/shortener-api.yaml` | 1 | contract-editor | contract-update | 728072a74c2e | 2 |

Generated source, test and configuration files (listed with hashes in `assembly-manifest`):

| Produced by | Files |
|---|---|
| implementer-risk (impl-auth-risk) | 21 |
| implementer-schema (impl-schema) | 1 |
| test-engineer-change (test-update) | 4 |

## Reliability

- Success rate: 100% (1 of 1 finished runs)
- Node executions: 12, attempts: 12, failed attempts: 0
- Retries: 0 (rate 0%), rollbacks: 0, fallbacks: 0, safe-stops: 0
- Mean time to recovery: n/a (nothing failed and recovered)
- End-to-end latency: 1 min 21 s; excluding time waiting for humans: 1 min 21 s
- Time spent waiting for approvals: 0.2 s

## Audit trail

- Entries: 108
- Hash chain: verified
- Head hash: `df4e34ee9087c991e56bd536303a6d2d12c6dd96477caf46d0470f38d57fbe60`

Store the head hash somewhere the run's operator cannot edit; it is what makes truncation of the log's end detectable.
