===ARTIFACT: change-design===
# Design: risk-based step-up authentication

## 1. Approach
Keep the sign-in flow and put one decision between "password correct" and "token issued". The decision is a pure scoring
function (`RiskEngine`) whose weights and thresholds are configuration. Everything else is small and additive: a challenge
service, device memory, and a second endpoint. This is the smallest change that satisfies the specification, and it stays
inside the `auth` feature package plus its configuration and schema.

## 2. Contract delta (backward compatible)
- `POST /auth/login` gains two optional headers, `X-Device-Id` and `X-Country-Code`, and two new responses: `202` with
  `{challenge_id, method, expires_in}` and `403` when blocked. `200` is unchanged.
- New `POST /auth/login/verify` with `{challenge_id, code}`; `200` returns the same token body as login.
- Existing clients send neither header and still get `200` unless history makes the attempt risky.

## 3. Data delta (forward-only migration `V2`)
- `users.last_login_country` (nullable).
- `trusted_devices(user_id, device_hash)`: devices proven by a successful sign-in, stored only as a keyed hash.
- `login_challenges`: pending second steps, storing a keyed hash of the code, never the code. Existing rows are unaffected.

## 4. Behaviour delta
1. Password check, lockout and the dummy-hash timing defence are unchanged and run first.
2. Score the attempt. ALLOW issues a token, remembers the country and trusts the device. STEP_UP issues a challenge and delivers
   the code through the `ChallengeSender`. DENY returns `403` and sends nothing.
3. A challenge is single-use, expires in five minutes, allows three attempts, is bound to the device that started it, and
   retires any older pending challenge. Issuing is capped at five per account per ten minutes.
4. Every verification failure other than too many attempts returns the same `401`.
5. Tokens gain an `amr` claim: `["pwd"]` or `["pwd","otp"]`.

## 5. Security
- Codes come from `SecureRandom`; both codes and device ids are hashed with HMAC-SHA256 under the service key, with a purpose label.
- Comparison is constant-time. Decisions are logged with the signals and score, never with the code (except in the
  development-only sender, which must be enabled explicitly).
- There is no default sender: with none configured the service fails at startup rather than silently skipping the second step.

## 6. Compatibility and rollout
Roll out with defaults. A step-up threshold above 100 effectively disables the feature without a code change. Rollback is a
redeploy of the previous version; the new tables and column are ignored by it.

## 7. Risks and trade-offs
| Decision | Alternative rejected | Why |
|----------|----------------------|-----|
| One-time code through a sender | TOTP authenticator app | No long-lived secret to store or enrol; weaker against phishing, noted as a limitation. |
| Device id supplied by the client | Fingerprinting | Fingerprinting is invasive and brittle; a client-held random id is honest about being a signal, not proof. |
| Policy as configuration | Hard-coded thresholds | Thresholds need tuning against real traffic without a release. |
| New country alone does not interrupt | Interrupt on any change | Travel and mobile networks make country changes common; combined signals are what matter. |

## 8. Work packages
| Package | Work | After |
|---------|------|-------|
| contract | update the API contract | design |
| schema | migration `V2` | design |
| risk | risk engine, challenge service, device trust, login changes, configuration | contract, schema |
| tests | unit and API tests for the above; existing tests untouched | contract |
===END===
