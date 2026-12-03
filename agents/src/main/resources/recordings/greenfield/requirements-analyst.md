Here is the normalised requirements specification.

===ARTIFACT: requirements-spec===
# Requirements specification: URL shortener

## 1. Functional requirements
| ID | Requirement | Traces to |
|----|-------------|-----------|
| FR-1 | Accept a long URL and return a short URL. Only `http` and `https` targets are accepted. | Brief 1 |
| FR-2 | Accept an optional custom alias; it becomes the short code. A taken alias is rejected. | Brief 2 |
| FR-3 | Accept an optional expiration date in the future; an expired link stops redirecting. | Brief 3 |
| FR-4 | `GET /{short_code}` answers `302` with the original URL in `Location`. | Brief 4, API |
| FR-5 | Record each successful redirect and expose per-link analytics: total clicks, clicks by country, clicks by day. | Brief 5 |
| FR-6 | Emit structured application logs carrying a correlation id for every request. | Brief 6 (see A-2) |
| FR-7 | Users can register and sign in. Signed-in users can list, delete and view analytics for their own links. | Brief 7 |
| FR-8 | Anonymous users can create links; such links have no owner. | Brief 1 (see A-3) |

## 2. Non-functional requirements
| ID | Requirement | Measurable target |
|----|-------------|-------------------|
| NFR-1 | Uniqueness: one short code maps to exactly one long URL. | Enforced by a unique database index, not only by application checks. |
| NFR-2 | Redirect latency. | p99 under 100 ms at the service, measured with a load test (not a unit test). |
| NFR-3 | Availability favoured over consistency. | A slow or failing analytics path must never delay or fail a redirect. |
| NFR-4 | Scale: 1 billion links, 100 million daily active users. | Code space of at least 10^12; stateless instances; cache in front of the store. |
| NFR-5 | Security. | Input validated at the edge; passwords hashed; short-lived tokens; no secrets in logs or code. |
| NFR-6 | Privacy. | No IP address or user agent stored for clicks. |

## 3. Ambiguities and assumptions
| ID | Ambiguity | Assumption made | Needs a human? |
|----|-----------|-----------------|----------------|
| A-1 | "Geographic data" does not say how location is obtained. | Country only, taken from a header set by the edge (CDN or gateway); the service never sees or stores IP addresses. | NEEDS-HUMAN if city-level data is wanted. |
| A-2 | "Logging ?": application logs, a logs table, or both. | Application logs go to stdout as structured JSON for a log platform. Click events are product data and live in a table. No separate audit-log table. | NEEDS-HUMAN if regulation requires an in-database audit trail. |
| A-3 | May anonymous users create links? | Yes, so the core flow needs no account. Managing links and reading analytics requires sign-in. | NEEDS-HUMAN. |
| A-4 | Which authentication scheme? | Username and password with short-lived bearer tokens. Passwordless and risk-based step-up are out of scope for the first version. | NEEDS-HUMAN. |
| A-5 | Should the same long URL always return the same short code? | No. Each request creates a new code, so two users never share a link or its analytics. | No. |
| A-6 | Is redirect a 301 or 302? | 302, as the API states; it also keeps click counting and expiry accurate. | No. |
| A-7 | 99.99% availability and 100 million daily users cannot be demonstrated by a single-node prototype. | The design shows how it would scale; the prototype demonstrates behaviour, not capacity. | No. |

## 4. Out of scope
Link editing, bulk creation, QR codes, custom domains, abuse and phishing detection, rate limiting at the edge
(planned for the gateway), refresh tokens, multi-factor and passwordless authentication.

## 5. Acceptance criteria
- AC-1: creating a link returns 201 with a short URL; opening it returns 302 with the original URL.
- AC-2: a duplicate alias returns 409 and leaves the original link unchanged.
- AC-3: a link past its expiry returns 410, including when the link was previously cached.
- AC-4: an unknown code returns 404.
- AC-5: invalid input (bad scheme, credentials in the URL, malformed alias, past expiry) returns 400 with a reason.
- AC-6: only the owner can list, delete or read analytics for a link; others get 403, anonymous callers 401.
- AC-7: repeated failed sign-ins lock the account temporarily; a wrong password and an unknown user look the same.
- AC-8: analytics totals equal the number of redirects served; dropped clicks are counted in a metric.
- AC-9: no stored click carries an IP address or user agent.
===END===
