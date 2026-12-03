> Sample output of `scripts/run-scenario greenfield --auto-approve-for-demo`. Approvals in this sample were granted automatically in demo mode and are not human review.

# Run report: greenfield-20261025-000619

| | |
|---|---|
| Result | **SUCCEEDED** |
| Started | 2026-10-25T00:06:20.029169900Z |
| Duration | 39.8 s |

## Plan and outcome

| Step | What | High-impact | Final state | Attempts |
|---|---|---|---|---|
| requirements | Interpret the brief, surface ambiguity | no | SUCCEEDED | 1 |
| design | Architecture and task breakdown | yes | SUCCEEDED | 1 |
| impl-core | Create, alias, expiry, redirect | no | SUCCEEDED | 1 |
| impl-analytics | Click recording and analytics | no | SUCCEEDED | 1 |
| impl-auth | Accounts, login, ownership | yes | SUCCEEDED | 1 |
| test-design | Test plan and automated tests | no | SUCCEEDED | 1 |
| assemble | Materialise artifacts into the workspace | no | SUCCEEDED | 1 |
| build-and-test | Build and run the tests | no | SUCCEEDED | 1 |
| docs | Architecture and runbook | no | SUCCEEDED | 1 |
| release-readiness | Evidence-based release assessment | yes | SUCCEEDED | 1 |

## Human oversight

| Step | Decision | By | Comment |
|---|---|---|---|
| design | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| impl-core | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| test-design | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| impl-auth | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |
| release-readiness | approved | demo-auto-reviewer | automatic approval (demo mode, no human review) |

> **Warning:** some approvals above were granted automatically in demo mode. They are not human review.

## Guardrails and policy findings

| Step | Outcome | Gate | Detail |
|---|---|---|---|
| impl-core | escalated to a human | policy | [CHG-001] artifact 'shortener-service/pom.xml' touches a sensitive area ('pom.xml') and needs human approval (and 1 more like it) |
| impl-auth | escalated to a human | policy | [CHG-001] artifact 'shortener-service/src/main/java/io/github/vineetsaharan/shortener/auth/AuthController.java' touches a sensitive area ('/auth/') and needs human approval (and 7 more like it) |
| test-design | escalated to a human | policy | [CHG-001] artifact 'shortener-service/src/test/java/io/github/vineetsaharan/shortener/auth/AuthApiTest.java' touches a sensitive area ('/auth/') and needs human approval (and 1 more like it) |

## Artifacts

Documents and records (each is written to `artifacts/` in the run folder):

| Artifact | Version | Produced by | Step | Content hash | Inputs |
|---|---|---|---|---|---|
| `api-contract` | 1 | human | intake | 91864716340b | 0 |
| `assembly-manifest` | 1 | orchestrator | assemble | 3926f0517b26 | 50 |
| `build-report` | 1 | build-runner | build-and-test | f8415d281d11 | 1 |
| `design-doc` | 1 | architect | design | fbff7cf33e24 | 2 |
| `docs/architecture.md` | 1 | doc-writer | docs | 5113d8aabb89 | 2 |
| `docs/release-readiness.md` | 1 | release-manager | release-readiness | aac5df9a0e6c | 4 |
| `docs/runbook.md` | 1 | doc-writer | docs | a59b0f93001d | 2 |
| `docs/test-plan.md` | 1 | test-engineer | test-design | 4101f5be682b | 3 |
| `requirement-brief` | 1 | human | intake | dab5cfa96bbe | 0 |
| `requirements-spec` | 1 | requirements-analyst | requirements | 3508246e4d3a | 2 |

Generated source, test and configuration files (listed with hashes in `assembly-manifest`):

| Produced by | Files |
|---|---|
| implementer-analytics (impl-analytics) | 5 |
| implementer-auth (impl-auth) | 8 |
| implementer-core (impl-core) | 22 |
| test-engineer (test-design) | 14 |

## Reliability

- Success rate: 100% (1 of 1 finished runs)
- Node executions: 10, attempts: 10, failed attempts: 0
- Retries: 0 (rate 0%), rollbacks: 0, fallbacks: 0, safe-stops: 0
- Mean time to recovery: n/a (nothing failed and recovered)
- End-to-end latency: 39.8 s; excluding time waiting for humans: 39.5 s
- Time spent waiting for approvals: 0.3 s

## Audit trail

- Entries: 117
- Hash chain: verified
- Head hash: `c5030bbf3651916245a29cca8e66a0bd70a2da1ee478a9e958225f696fe12944`

Store the head hash somewhere the run's operator cannot edit; it is what makes truncation of the log's end detectable.

