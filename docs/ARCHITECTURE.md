# Architecture overview

This system does one thing: it lets agents carry out software work (here, building and changing a URL shortener) while people keep
the decisions that matter. Everything below is in service of that. It has two layers, and the first is the one being demonstrated.

| Layer | Purpose |
|-------|---------|
| **Orchestrator** | Runs a plan of steps under explicit rules: what may start when, what must be true before and after, who must approve, and what happens when something goes wrong. Records everything in a tamper-evident log. |
| **The shortener (and its gateway)** | The product the agents build and change. It is also a real, runnable service with its own tests. |

Read this with [DECISIONS.md](DECISIONS.md) (why each choice was made), [SCENARIOS.md](SCENARIOS.md) (the three demonstrations) and
[TESTING.md](TESTING.md) (how each claim here is checked). Where something is designed but not built, the text says so.

## 1. The system at a glance

![Architecture: the orchestrator, the product it builds, and the control flow of one step](architecture.svg)

The same system, with the module names, as a diagram that GitHub draws from text:

```mermaid
flowchart LR
    subgraph People
        R[Reviewer]
    end
    subgraph Orchestrator
        UI[Angular dashboard] --> API[orchestrator-api<br/>REST, per-reviewer tokens]
        CLI[Command-line runner] --> RUN
        API --> RUN[DemoRunner<br/>one execution path]
        RUN --> ENG[WorkflowEngine<br/>graph, gates, retries,<br/>approvals, safe-stop]
        ENG --> POL[Policy engine]
        ENG --> ART[(Artifact store<br/>versioned, with lineage)]
        ENG --> AUD[(Audit log<br/>hash-chained file)]
        ENG --> JRN[(Run journal<br/>H2 or PostgreSQL)]
        ENG --> AG[Agents<br/>ModelProvider]
        AG --> WS[Sandbox workspace<br/>snapshots, Maven build]
    end
    R --> UI
    R --> CLI
    subgraph Product
        GW[Gateway :8000] --> SH[Shortener :8080<br/>management :8081]
        SH --> DB[(Shortener database)]
    end
    WS -. builds and tests what agents produce .-> SH
```

The agents never talk to the product's running instance. They produce files; the orchestrator assembles them in a sandbox folder,
builds and tests them there, and only then records the result.

## 2. Modules

| Module | Contents | Depends on |
|--------|----------|------------|
| `orchestrator-core` | Graph, node state machine, engine, policy engine, artifact store, audit log, metrics, run journal port. No framework. | nothing but Jackson |
| `agents` | `ModelProvider` and the scripted provider, agent definitions and prompts, sandbox workspace, codebase and impact analysis, the three scenario workflows and their replays | core |
| `cli` | `DemoRunner` (the one place a run is set up and executed), console and automatic reviewers, report writer | core, agents |
| `orchestrator-api` | REST API, reviewer authentication, JDBC run journal, Flyway migration, resume | core, agents, cli |
| `dashboard` | Angular: plan graph, approvals, questions, audit trail, metrics | orchestrator-api (HTTP) |
| `shortener-service` | The product, currently v2 | none of the above |
| `gateway` | Public edge in front of the shortener | none of the above (HTTP) |
| `scenarios/baseline` | The product frozen at v1, the starting point of the brownfield scenario | |
| `load-tests` | Gatling simulation, opt-in | a running shortener |

The shortener and gateway share no code with the orchestrator. That is deliberate: the orchestrator changes the shortener as an
outside party would, through files and a build, not through shared classes.

## 3. The orchestration model

### 3.1 A plan is a graph with gates

A workflow is a directed acyclic graph. Each node has a description, the nodes it depends on, a `highImpact` flag, and a binding that
says *how* it runs: the action, entry and exit gates, a retry policy, an optional fallback, an optional rollback, an optional skip
condition, an optional planner, and whether it is `safeToRerun`.

- **Parallel paths and joins.** Every node whose dependencies are satisfied starts together, on virtual threads. A node with several
  dependencies starts only when all are done, which is the synchronisation point. Greenfield runs four implementation tracks this way.
- **Gates.** An entry gate must pass for the node to start; exit gates must pass before its output is accepted. A gate can fail the
  attempt, force a human approval, or stop the whole run.
- **Conditional steps.** A node can be skipped, with a recorded reason, if a condition on earlier outputs holds just before it would
  start. The ambiguous scenario uses this so a clear request does not interrupt anyone.
- **Bounds.** At most 200 nodes in a plan, 25 added by one extension, and an attempt budget across the run (200 in the demo runner).

### 3.2 Node lifecycle

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> READY: dependencies satisfied
    READY --> RUNNING
    RUNNING --> AWAITING_APPROVAL: high impact or escalated
    AWAITING_APPROVAL --> SUCCEEDED: approved
    RUNNING --> SUCCEEDED
    RUNNING --> FAILED: attempt failed
    AWAITING_APPROVAL --> FAILED: rejected
    FAILED --> RETRYING: attempts left, or fallback
    RETRYING --> RUNNING
    FAILED --> ROLLED_BACK: out of attempts
    SUCCEEDED --> STALE: an upstream output changed
    STALE --> READY
    PENDING --> SKIPPED: skip condition holds
    PENDING --> CANCELLED: safe-stop
    RUNNING --> CANCELLED: safe-stop
```

Illegal moves are rejected, not tolerated: a transition the table does not allow throws, and the engine safe-stops on it.
`FAILED` is deliberately not terminal; retry, fallback or rollback is the engine's decision.

### 3.3 What the engine does for one node

```mermaid
sequenceDiagram
    participant E as Engine
    participant A as Agent
    participant G as Gates and policy
    participant H as Person
    participant S as Artifact store
    participant L as Audit log
    E->>G: entry gates
    loop up to maxAttempts, then the fallback once
        E->>L: ATTEMPT_STARTED
        E->>A: execute (with feedback from earlier failures)
        A-->>E: proposed artifacts (nothing stored yet)
        E->>G: inputs exist? exit gates, policy rules
        opt planner proposes new steps
            E->>L: PLAN_PROPOSED
        end
        opt high impact, escalated, or plan growth
            E->>H: approval request (with the exact outputs and added steps)
            H-->>E: approve or reject, under the reviewer's name
        end
    end
    E->>S: store outputs with lineage (only now)
    E->>L: ARTIFACT_STORED, PLAN_EXTENDED, NODE_TRANSITION
```

Two properties matter more than the rest. **Agents propose; the engine stores.** An agent's output enters the shared record only
after the gates and any approval, so the model never controls what becomes fact. **A node's failure is explained to its next attempt:**
the failure reason, and any reviewer's rejection comment, are passed back as feedback.

### 3.4 When something goes wrong

| Situation | What happens |
|-----------|--------------|
| An attempt fails (agent error, gate, rejection) | `FAILED`, then `RETRYING` with exponential backoff, up to the node's `maxAttempts` |
| Primary attempts exhausted | The fallback runs once, if one is defined |
| Still failing | The node's rollback runs (for example, restoring a workspace snapshot), the node is `ROLLED_BACK`, and the run **halts**: nothing new starts, work in flight finishes |
| A critical policy finding, an exhausted attempt budget, an approval or answer that never arrives, an engine error, a failed rollback, a failed journal write, an operator command | **Safe-stop:** no new node starts, waiting approvals are released, unfinished nodes are `CANCELLED`, and the run ends `STOPPED` in a state that can be resumed. The run's report is produced only after the stop has finished cancelling (D66) |
| The process dies | The run is `INTERRUPTED` at the next start and can be resumed by a person (section 3.9) |

The rule behind the table: when the engine cannot be sure, it stops and asks. It never approves, answers or guesses on a person's behalf.

### 3.5 Human checkpoints

There are two kinds, and they are different on purpose.

- **Approval** accepts or rejects a specific output. It is required when the graph marks the node `highImpact`, when the binding says
  so, when a policy rule escalates (for example, an output that touches authentication or a database migration), and always when a
  step proposes to grow the plan.
- **Questions** supply information only a person has. Answers are validated against the offered options, recorded under the person's
  name as decision lineage, and used by later steps. No answer means a safe-stop.

Identity is taken from the reviewer's own bearer token, never from the request body, so the audit trail's "who" cannot be forged by
a caller. The demo-only `--auto-approve-for-demo` reviewer files everything under the name `demo-auto-reviewer`, and the report says
in several places that this is not human review.

### 3.6 Re-planning

Two mechanisms exist, and only one is exercised by the scenarios.

- **Plan growth under approval (used).** A node's accepted output can add new nodes. The engine validates the addition (new ids,
  dependencies on live nodes, size limits, still acyclic), shows the approver the exact steps, applies it only after approval and
  before the proposing node completes, and never allows an existing node to be changed. The ambiguous scenario grows from 3 steps to
  14 this way.
- **Invalidating downstream work (built, tested, not triggered by any scenario).** `engine.outputChanged(node, reason)` marks every
  finished or running descendant `STALE`, withdraws their approvals and re-runs them. It is covered by engine tests; no scenario or
  screen calls it yet.

### 3.7 Context and decision lineage

Every artifact (a requirement, a design, a code file, a build report) is stored as an immutable, versioned record with its content
hash, who produced it, which node produced it, why, and **the exact versions of the artifacts it was derived from**. Storing the same
content with the same inputs again is a no-op, so a re-run that changes nothing cascades into nothing. From any release assessment
you can walk back through the evidence to the original requirement and the person who approved each step.

### 3.8 Policy guardrails

A policy engine runs on every agent output. The strictest finding decides: `CRITICAL` stops the run, `BLOCK` fails the attempt (the
agent retries with the finding as feedback), `ESCALATE` forces human approval.

| Rule | Concern | Effect |
|------|---------|--------|
| SEC-001 no secrets | Credentials in generated artifacts | CRITICAL: halt and rotate, do not retry |
| SEC-002 path containment | Absolute paths, `..`, or files outside the allowed prefixes | CRITICAL for escapes, BLOCK for mistakes |
| SEC-003 unsafe code | OS command execution, Java deserialization, reflective loading, weak hashes, SQL built by concatenation | BLOCK |
| SEC-004 dependency allowlist | A generated `pom.xml` may only depend on vetted groups | BLOCK |
| CHG-001 sensitive areas | Output that touches authentication, security, migrations, the API contract or the build | ESCALATE to a person |
| CHG-002 change size | One node proposing an unreviewably large change | BLOCK (split the work) |
| CMP-001 sensitive data | Social security or card numbers in samples and docs | BLOCK |
| CMP-002 required evidence | Release readiness without the test report, runbook and so on | BLOCK |

Agents also work inside a declared **grant**: each reads named artifacts and may write only paths or names it was given. A proposal
outside the grant fails the attempt.

### 3.9 Durability, audit and metrics

- **Audit log.** One JSON object per line; each entry's hash covers its content and the previous entry's hash. Writes are flushed to
  disk before the call returns. Opening an existing log verifies the whole chain and refuses to continue a broken one. Storing the
  head hash somewhere the writer cannot reach is what would make deletion of the tail detectable; the chain alone cannot show that.
- **Metrics** are computed from the audit log, so they are only as trustworthy as the chain: success rate, node executions, attempts
  and retries, rollbacks and fallbacks, approvals granted and rejected, escalations, safe-stops, mean time to recovery, end-to-end
  latency with and without time spent waiting for people, and per-node durations. "Waiting for people" is the time the run was
  held up: something awaited an approval or an answer and no step was working, with overlapping waits counted once.
- **Run journal.** Working state (the run, the last state of each node, every artifact version) is written to H2 or PostgreSQL as
  things happen, so a restarted service knows its runs. It is written *after* the change it records, so it can only be behind
  reality; a failed write safe-stops the run.
- **Resume.** A person asks for it. Finished steps are kept; the rest run again; a waiting approval is asked again about the new
  output. It refuses, leaving the run as it was, when the audit log fails verification, when approved plan growth cannot be reproduced
  and matched against the audit record, when stored artifact content no longer matches its hash, or when a step that may have changed
  the workspace was interrupted part-way (`assemble` and `apply-changes`; builds are marked safe to re-run). Reasons and limits are in
  DECISIONS D29 to D34.

### 3.10 Where autonomy stops

| Agents may | Agents may not |
|------------|----------------|
| Read the artifacts they are given | Read or write outside their grant |
| Propose artifacts, and propose plan additions | Store an artifact, or add a step, without the engine and a person |
| Be retried with feedback, or replaced by a fallback | Approve, answer a question, or change a gate or policy |
| Have their files built and tested in the sandbox folder | Hand in a file that lands outside the sandbox folder |
| | Edit the audit log or the journal |

| People | The engine never does on their behalf |
|--------|---------------------------------------|
| Approve or reject high-impact output | Approve by default or on timeout (a timeout stops the run) |
| Answer questions | Guess an answer |
| Stop a run, resume a run | Resume unattended |

## 4. The agents layer

- **`ModelProvider`** is the only seam to a model. The scripted provider returns recorded answers keyed by agent role and attempt, so
  runs are repeatable and free. A live provider would implement the same interface; it is **not built**. What is replayed is
  the agents' words; the workflow engine, policy checks, impact analysis, builds, audit log and metrics are real (see SCENARIOS.md).
- **Workspace.** A sandbox folder with snapshot and restore (build output excluded), path containment, and a Maven runner with a
  timeout. Generated code is built and tested there before anything is called done. It is a folder, **not a security boundary**:
  the limits above apply to the files agents hand in, not to what that code can do while it is built and tested. A live provider
  would need the build isolated (for example in a container with no secrets and no network) first.
- **Codebase reasoning.** For brownfield work, JavaParser reads the real source and builds a model of types, dependencies, endpoints,
  entities and tables; the impact analysis ends in machine-readable scope lines, and a gate holds every later change to them.

## 5. The shortener

### 5.1 Request paths

```mermaid
sequenceDiagram
    participant C as Client
    participant G as Gateway
    participant U as UrlResolver
    participant D as Database
    participant Q as Click queue
    C->>G: GET /abc1234
    G->>U: forward (tokens not needed)
    alt cache hit
        U-->>G: 302 Location (no database)
    else miss
        U->>D: one lookup by code
        D-->>U: row, or nothing
        U-->>G: 302, 404, or 410 if expired
    end
    U->>Q: enqueue click, return at once
    G-->>C: response
    Q->>D: a single worker writes in the background
```

- **Codes.** A database sequence hands each instance a block of 100 ids. Each id is scrambled by a multiplier coprime with 62^7 and
  written in base 62 as 7 characters. The scramble is a bijection, so two ids can never give the same code and uniqueness needs no
  collision handling; the unique constraint remains as the backstop. 62^7 is about 3.5 trillion codes, against a target of 1 billion
  links. The scramble hides creation order from casual observers; it is not encryption.
- **Custom aliases** share the same column and unique constraint (3 to 30 characters of `A-Z a-z 0-9 _ -`); a clash is a 409.
- **Redirect.** 302, not 301, so browsers do not cache it forever and expiry and click counting stay accurate. Unknown is 404, expired is 410.
  A hit costs an in-process cache lookup and a clock comparison. Unknown codes are cached briefly (30 s) so a scan for random codes
  does not become a query per request. Found links are cached for up to 10 minutes with their expiry, so an expired link is never served.
- **Analytics are off the hot path.** A click is queued and a background worker writes it. If the queue is full the click is dropped and
  counted: losing an analytics event is acceptable, making a redirect wait is not. Events still queued when the process dies are lost
  (in-memory by design). Country is read from a header the edge sets; the gateway sees to it that a client cannot set it (section 6).
- **Availability over consistency.** The redirect never depends on analytics, and a stale cache entry can at worst serve a link for
  seconds after its owner deleted it.

### 5.2 Accounts and risk-based sign-in

Passwords are hashed with BCrypt (strength 12) under a NIST SP 800-63B style policy: 12 to 128 characters, no composition rules, and a
check against a small list of commonly guessed passwords (a stand-in; production should check a large breached-password corpus).
Five failed attempts lock an account for 15 minutes.
A correct password is then scored, not simply accepted: a new device, a new country, recent failures, and a missing device id each add
a configured weight. Below 40 the sign-in proceeds; from 40 a one-time code is required (5 minutes, 3 attempts, rate-limited); from 90
the attempt is refused. The engine is pure and deterministic, and its weights and thresholds are configuration, so the policy can be
tuned without a release. Tokens are HS256 JWTs valid for 15 minutes. The one-time code goes through a pluggable sender with no
production default: the service refuses to start unless one is configured, and the `log` sender exists for local development only.

### 5.3 Data model

| Table | Holds |
|-------|-------|
| `users` | Accounts, password hash, lock state, last login country |
| `short_urls` | Code (unique), long URL, owner, alias flag, expiry |
| `click_counts`, `click_events` | Totals, and one row per click with day, country and referrer host (no IP, no user agent) |
| `trusted_devices`, `login_challenges` | Devices a user has verified; pending one-time codes |
| `short_code_seq` | Block allocator for codes |

Schema changes are forward-only Flyway migrations (V1 initial, V2 risk-based login).

## 6. The gateway

The gateway is the only thing that should be reachable from outside. It forwards `POST /auth/**`, `/urls` and `/urls/**`, and `GET`
of anything shaped like a short code. The gateway also serves the shortener's own small web page (three files at `/app/`, and a redirect
from `/`; DECISIONS D65), which never reaches the shortener. Every other path is a 404 that never reaches the shortener.

| Concern | What it does |
|---------|--------------|
| Tokens | Verifies signature, issuer and expiry exactly as the shortener does, refuses bad ones early, forwards the token unchanged (the shortener checks again). A token that is present on the optional `POST /urls` must be valid. Redirects have their `Authorization` header dropped. |
| Rate limits | Per client address, in-memory token buckets with separate budgets for sign-in (burst 5, then 6/min), link creation (burst 10, then 60/min) and everything else (burst 200, then 100/s). Bounded memory, idle expiry. |
| Trusted headers | Whatever the client sends as `X-Country-Code` is dropped. It is set only from a source the operator names (for example a CDN's `CF-IPCountry`), and only if it is two letters. `X-Forwarded-For` is trusted only when switched on, and then only its last entry. |
| Correlation | One id per request, reused from the caller only if it matches the shortener's safe pattern, sent upstream, echoed once, and present in every error body and access-log line. |
| Failure | Bounded timeouts (2 s connect, 10 s answer); redirects are retried twice on 502/503; every failure is a short problem response with no addresses or exception text. |

The filters are plain web filters rather than gateway filters, because gateway filters only run for requests that match a route, and a
flood of requests for paths that do not exist must be limited and traced too.

## 7. Runtime topology

| Process | Public port | Management port | Needs |
|---------|-------------|-----------------|-------|
| `gateway` | 8000 | 8100 (health, Prometheus) | `SHORTENER_JWT_SECRET` (same as the shortener), `SHORTENER_URL` |
| `shortener-service` | 8080 (keep unreachable from outside) | 8081 | `SHORTENER_JWT_SECRET`, `SHORTENER_BASE_URL` set to the gateway's address |
| `orchestrator-api` (+ dashboard) | 8090 | health on the same port | at least one `ORCHESTRATOR_REVIEWERS_<NAME>` token |

The orchestrator API is not behind the gateway: it has its own reviewer-token authentication and is an internal tool, not a public
surface. See [SETUP.md](SETUP.md) for how to start each.

## 8. Scale: a design argument, not a result

The stated targets are 1 billion links and 100 million daily active users. Arithmetic, with assumptions named:

- **Traffic.** Assuming 10 redirects per active user per day, that is about 1 billion redirects a day: roughly 11,600 requests per
  second on average and, allowing a peak of three times that, about 35,000. Reads outnumber writes by orders of magnitude.
- **Storage.** About 500 bytes a link is roughly 500 GB for 1 billion links. That fits one large PostgreSQL instance, and partitions
  comfortably by code.
- **Keyspace.** 3.5 trillion codes against 1 billion links: about 0.03% used.

What was **measured**: on one Windows laptop, over loopback, against an in-memory H2 database, a Gatling run of 7,129 requests at about
204 per second had no failures, a redirect 95th percentile of 4 ms (the assertion is under 100 ms) and a creation 95th percentile of 9 ms.
That shows the application path is cheap. It says nothing about PostgreSQL, a real network, multiple instances, or 35,000 requests per
second.

What would change to reach the target, in the order I would do it: a shared cache tier (Redis) in front of a replicated read path;
a key-value store such as DynamoDB or Cassandra for `short_urls` (the lookup is by primary key, and the repository is the seam);
click events through a durable log (Kafka) instead of an in-memory queue; several stateless gateway and shortener instances behind a
load balancer, with the rate limiter moved to a shared store; and per-region deployment for the 99.99% availability goal. None of this is built.

## 9. Trust boundaries

| Boundary | Rule |
|----------|------|
| Client to gateway | Nothing a client sends is believed except a valid token and the bytes of the request. Country, forwarded addresses and correlation ids are filtered. |
| Gateway to shortener | The shortener still verifies tokens itself. The gateway adds no identity header, so there is nothing to forge. Keep the shortener's port unreachable from outside: a direct caller could set `X-Country-Code`. |
| Agent to engine | Agents return proposals. Policy checks, grants and approvals decide what is stored. |
| Reviewer to orchestrator | Identity comes from the token; the token is the only credential, and it exists only in the environment. |
| Disk | The audit log is verified on open; stored artifacts are checked against their hashes on resume. |

Secrets: signing keys, reviewer tokens and database passwords come from environment variables only and are never written to a file,
a log or a report.

## 10. Where each assessment requirement lives

| Requirement | Mechanism | Evidence |
|-------------|-----------|----------|
| Requirement understanding | Change intake, and a scored ambiguity check with readable rules that asks a person when the request is vague | Ambiguous scenario, `VaguenessAnalyzer` |
| Task decomposition | Plans as graphs with explicit dependencies: 10, 12 and 3-growing-to-14 steps | SCENARIOS.md, run reports in `docs/samples` |
| Codebase reasoning | JavaParser model, impact report with enforced scope, regression proof | Brownfield scenario, `CodebaseAnalyzer`, `ImpactAnalyzer` |
| Workflow orchestration | Section 3 | `orchestrator-core`, `EngineAdaptivePlanTest`, `EngineResumeTest` |
| Output generation | Real code, API contract, schema migration and tests, built and tested in a sandbox | 134 tests before, 165 after the brownfield change |
| Validation and risk control | Policy rules, gates, regression gate, approval, rollback | Section 3.8, TESTING.md |
| Controlled autonomy | Grants, approvals as the only way forward, no default approval | Section 3.10 |
| Final summary | [FINAL_SUMMARY.md](FINAL_SUMMARY.md) | |
