===ARTIFACT: design-doc===
# Design: URL shortener service

## 1. Components and responsibilities
Packages by feature inside one Spring Boot service (`io.github.vineetsaharan.shortener`):

| Package | Responsibility |
|---------|----------------|
| `url` | Create, validate, resolve and delete links; short-code generation; the redirect endpoint. |
| `analytics` | Record clicks off the request path; per-link analytics queries and endpoint. |
| `auth` | Registration, login, token issue and verification, security configuration. |
| `common` | Problem responses (RFC 7807), correlation ids, configuration, clock. |

The service is stateless. State lives in the relational store; caches are per instance.

## 2. Data model
- `users(id, username UNIQUE, password_hash, created_at, failed_attempts, locked_until)`
- `short_urls(id, short_code UNIQUE, long_url, owner_id NULL, custom_alias, created_at, expires_at NULL)`
- `click_counts(short_code PK, total)` - one row per link, created with the link, only ever incremented atomically.
- `click_events(id, short_code, clicked_at, country, referrer_host)` - no IP address, no user agent.

**Uniqueness:** `short_urls.short_code` has a unique index. Application checks are an optimisation and a friendly
error; the index is the guarantee, and a lost race is turned into a 409 (alias) or a retry (generated code).

## 3. Short-code generation
Chosen: a database sequence reserved in blocks of 100 per instance, scrambled by a multiplier coprime with 62^7, and
encoded in base62 to a fixed 7 characters.
- **Why:** no collisions by construction (the multiplication is a bijection), one database round trip per 100 links,
  and codes do not reveal creation order to casual observers.
- **Rejected:** hashing the URL (collisions, and the same URL would share one code); random codes with retry
  (collision rate grows with the table); a plain counter (guessable, sequential).
- **Failure modes:** an instance that stops loses the unused part of its block (harmless gaps). If the sequence step
  and the configured block size disagree, ids would repeat, so the first use verifies they match and fails fast.
- **Not a secret:** codes are unguessable only in the casual sense. Access control never relies on a code.

## 4. Request flows
- **Create:** validate input, pick or generate a code, insert the link and its counter row in one transaction,
  evict any cached "unknown" entry for the code.
- **Redirect:** per-instance cache lookup; on a miss, read the link by code; compare the expiry with the clock on every
  request, including cache hits; answer 302 (or 404, or 410). Unknown codes are cached for 30 seconds so scans cannot
  turn every request into a query.
- **Click recording:** the redirect enqueues an event and returns. A background worker writes event and counter
  increment. A full queue drops the event and increments a metric.

## 5. Security
- Edge validation of every input; error bodies never contain internals.
- Passwords: length-based policy (NIST SP 800-63B style), BCrypt, temporary lockout, uniform failure responses.
- Tokens: HS256, 15 minute lifetime, issuer checked, secret from the environment.
- Operations endpoints on a separate management port with their own security chain.
- Rate limiting is deliberately not in the service; it belongs at the gateway.

## 6. Decisions and trade-offs
| Decision | Alternatives rejected | Why |
|----------|-----------------------|-----|
| 302 redirect | 301 | A 301 is cached by browsers indefinitely, hiding clicks and surviving expiry or deletion. |
| Availability over consistency for analytics | Synchronous write per redirect | Redirect latency and availability must not depend on the analytics path. |
| Per-instance cache | Shared cache (Redis) | Simpler and faster; costs up to ten minutes of staleness after a delete on other instances. |
| Country from an edge header | IP geolocation in the service | Avoids handling IP addresses entirely. |
| In-memory click queue | Durable log (Kafka) | Adequate for the prototype; events in the queue are lost on a crash. |
| Plain SQL for counters and reports | ORM for everything | The counter update must be one atomic statement and the reports are simple aggregates. |

## 7. Risks and mitigations
| Risk | Mitigation |
|------|------------|
| Sequence hot spot at very high create rates | Block allocation; shard the sequence per region if needed. |
| Cache stampede on a viral link | Positive cache per instance; consider request coalescing. |
| Abuse (phishing links) | Out of scope here; gateway rate limits now, reputation checks later. |
| Account enumeration | Identical responses and equal work for unknown users and wrong passwords. |
| Analytics loss on crash | Metric for drops; durable queue is the documented next step. |

## 8. Task breakdown
| Package | Work | Depends on |
|---------|------|------------|
| core | schema, application entry, `url` and `common` packages | design |
| analytics | click store, recorder, analytics endpoint | design |
| auth | users, password policy, tokens, security config (high-impact) | design |
| tests | test plan and automated tests | requirements, design |
Core, analytics, auth and tests are independent and can run in parallel; assembly joins them.
===END===
