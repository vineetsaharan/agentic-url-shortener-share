# Project instructions for AI assistants

This repo is an agentic SDLC orchestrator that builds and governs a URL shortener. See `docs/DECISIONS.md` for the agreed design.

## Working rules

* **Spec first.** API behaviour is defined in `specs/shortener-api.yaml`. Change the spec before changing controllers, and say so in the change.
* **Human owns approvals.** Never auto-approve a gate, bypass a policy rule, or edit the audit log by hand. Changes to auth, schema, or the public API are high-impact and need an approval step.
* **No secrets.** API keys come from environment variables. Never write one into a file, test, log or doc.
* **Small, tested changes.** Every behaviour change ships with a test. Run the full build before declaring work done.
* **Honest reporting.** If a test fails or a step was skipped, say so. Record anything cut or unfinished in `docs/` as a limitation.
* **AI usage log.** When AI-generated output was wrong or needed correction, add an entry to `docs/AI_USAGE_LOG.md` (what was wrong, how it was caught, the fix).

## Conventions

* Java 21, Spring Boot 4, constructor injection, immutable DTOs (records), no field injection.
* Packages by feature, not by layer, inside each module.
* Validate all external input at the edge; return RFC 7807 problem responses for errors.
* Log as structured JSON with a correlation ID; never log tokens, passwords or full URLs containing credentials.
* Redirects use HTTP 302; unknown code is 404; expired link is 410; duplicate alias is 409.
