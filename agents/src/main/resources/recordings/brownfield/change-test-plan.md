===ARTIFACT: docs/change-test-plan.md===
# Test plan: risk-based step-up authentication

## What is new
| Level | Coverage | Where |
|-------|----------|-------|
| Unit | Every risk signal and threshold, thresholds inclusive, score capped at 100, policy changes by configuration alone, keyed hashing is purpose-bound | `RiskEngineTest` |
| API | First sign-in allowed; familiar device frictionless; new device gets a challenge and no token; right code completes and records both factors; wrong code leaves the challenge usable; three wrong codes kill it; single use; expiry; device binding; identical failure responses; older challenge retired; flood cap; combined signals refused | `RiskBasedLoginApiTest` |
| Storage | Neither the code nor the device id is stored in clear text | `RiskBasedLoginApiTest` |

## Regression net (existing tests, unchanged)
From the impact analysis, these exercise the sign-in feature and must all still pass: `AuthApiTest`, `PasswordPolicyTest`, and
through the shared sign-in helper `UrlApiTest` and `AnalyticsApiTest`. The rest of the suite guards the features the change must
not disturb. The release is blocked unless the number of tests that ran after the change is at least the number before, with
no failures.

## Abuse cases
Code guessing (attempt limit), code replay (single use), interception (device binding), channel flooding (issue cap),
username probing (uniform responses), and a downgrade where an attacker omits the device header (counts as a signal, never as trust).

## Known gaps
- Thresholds are untested against real traffic; the defaults are a starting point.
- Delivery through a real channel (email, SMS) is outside what these tests can show.
- No test exercises two instances sharing one database under concurrent sign-ins.
===END===
