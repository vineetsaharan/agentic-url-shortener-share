Here is the normalised change specification.

===ARTIFACT: change-spec===
# Change specification: risk-based step-up authentication

## 1. The change
After this change, a correct password does not always sign a user in on its own. The service scores each sign-in attempt
against risk signals (an unfamiliar device, a country change, repeated recent failures). Low risk signs in as today. Medium
risk requires a second step, a one-time code delivered out of band, before a token is issued. Very high risk is refused even
with the right password.

## 2. Must not change
- Registration, the response to a successful low-risk sign-in (`200` with the same token body), and every URL-shortening,
  redirect and analytics endpoint behave exactly as before.
- Existing clients that send only username and password keep working: all new request inputs are optional headers.
- Account lockout after repeated wrong passwords, and the identical response for a wrong password and an unknown user.
- A user's very first sign-in has no history to compare against and must not be interrupted.

## 3. Acceptance criteria
- AC-1: a sign-in from a device the account has used, in the usual country, returns a token as before.
- AC-2: a sign-in from a new device on an account that has proven devices returns `202` with a challenge and no token.
- AC-3: the correct code, within five minutes and three attempts, completes the sign-in; a token then records both factors.
- AC-4: a code cannot be reused, cannot be used from another device, and every failure looks identical to the caller.
- AC-5: several strong risk signals together return `403` and send no code.
- AC-6: neither the code nor the device identifier is stored in clear text.
- AC-7 (preservation): the complete existing test suite still passes, with no test removed.

## 4. Ambiguities and assumptions
| ID | Ambiguity | Assumption | Needs a human? |
|----|-----------|------------|----------------|
| A-1 | Which second factor? | A one-time code (6 digits, five minutes, three attempts) delivered through a pluggable sender. Authenticator apps and passkeys are later work. | NEEDS-HUMAN |
| A-2 | How is the code delivered? | Through a `ChallengeSender` the deployment provides (email, SMS). The service refuses to start without one. A log-based sender exists for development only. | NEEDS-HUMAN |
| A-3 | What counts as "risky"? | Unfamiliar device (weight 40), new country (30), three or more recent failures (20), no device id (10). Step up at 40, refuse at 90. These are configuration, not code, and are uncalibrated defaults. | NEEDS-HUMAN |
| A-4 | How does the service know the device and country? | The client sends a device id header; the edge sends a country header. Neither is proof, so both only feed a score. | No |
| A-5 | Does a new device trigger a challenge for brand-new accounts? | No. Without any proven device there is nothing to compare against. | No |

## 5. Out of scope
Passwordless login, authenticator apps, trusted-device management screens, account recovery, per-IP rate limiting (belongs
at the gateway), and changes to anything outside the sign-in feature.
===END===
