# Requirement brief: URL shortener

Source: the engineering assessment brief and the requirement notes supplied with it, reproduced without
interpretation. Ambiguities are left in; the first workflow step is expected to surface them.

## Functional
1. Users submit a long URL and receive a shortened version.
2. Users can specify a custom alias for the short URL (for example `short.ly/my-custom-alias`).
3. Users can specify an expiration date for the short URL.
4. Users reach the original URL by using the short URL.
5. Analytics on link clicks (for example click counts, geographic data).
6. Logging ("?" in the notes: undecided whether this means application logs, a logs table, or both).
7. User authentication and account management.

## Non-functional
8. Each short code maps to exactly one long URL (uniqueness).
9. Redirection with minimal delay (under 100 ms).
10. Reliable and available 99.99% of the time; availability is preferred over consistency.
11. Scales to 1 billion shortened URLs and 100 million daily active users.

## Core entities
Original URL, short URL, user, and "logs table ?" (undecided).

## API
- `POST /urls` with `long_url`, optional `custom_alias`, optional `expiration_date`; returns `short_url`.
- `GET /{short_code}` answers an HTTP 302 redirect to the original URL.

## Delivery expectations
Built through an agentic, governed workflow: requirement understanding, task decomposition, design,
implementation, tests, documentation and release readiness, with explicit human approval for high-impact
changes, policy guardrails, retries, rollback, safe-stop, audit and reliability metrics. Humans own oversight,
approvals and final quality.
