# Cover note

A cover note to send with the repository. Everything here is taken from the other documents in this folder;
where a number appears, its source is named.

> **What this is.** A governed agentic workflow engine, and the URL shortener it builds and changes. The engine is what I would ask
> you to assess. It takes a requirement through requirements, design, implementation, testing, documentation and release readiness as
> an explicit dependency graph with entry and exit gates, parallel paths with joins, human approvals, bounded retries, rollback,
> safe-stop, policy checks on every output, a tamper-evident audit log and reliability metrics. It is driven from a console, a REST
> API or an Angular dashboard.
>
> **The three scenarios** are greenfield (build the shortener), brownfield (add risk-based step-up login to the existing system) and
> ambiguous ("make login more secure", where the plan is not known at the start and grows only after a person answers questions and
> approves the added steps). Each runs end to end with `scripts/run-scenario` and ends in a report under `runs/<id>/report.md`.
>
> **One thing to know first.** The agents replay recorded answers behind a `ModelProvider` interface. There is no live language
> model in the loop. The engine, policy checks, impact analysis, Maven builds, audit log and metrics are real, and the code the agents
> "write" is the actual product, but the scenarios show how agents are *governed*, not how well a model codes. I chose this so that
> runs are repeatable and the governance can be tested exactly; the cost is stated in `docs/FINAL_SUMMARY.md` section 5.
>
> **Where it falls short of the brief.** Re-planning when an upstream output changes is built and engine-tested, but no scenario
> triggers it (plan *growth* under approval is demonstrated). The 99.99% availability and 100-million-user targets are argued in
> `docs/ARCHITECTURE.md` section 8, not measured. Only Windows was tried. The full list is `docs/FINAL_SUMMARY.md` section 8.
>
> **Where to start.** `docs/FINAL_SUMMARY.md` (plan, rationale, risks, assumptions, limitations), then `docs/SETUP.md`,
> `docs/ARCHITECTURE.md`, `docs/SCENARIOS.md` and `docs/TESTING.md`. How AI was used and corrected is in `docs/AI_USAGE_LOG.md`.
