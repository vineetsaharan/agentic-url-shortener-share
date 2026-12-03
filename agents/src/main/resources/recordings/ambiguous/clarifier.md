Before I can plan this, a few answers are needed.

===ARTIFACT: questions===
id: threat
text: Which threat should this change protect against most?
context: Different threats need different controls; the answer decides which control is built first.
options: account takeover from an unfamiliar device | credential stuffing with leaked passwords | weak or reused passwords
---
id: friction
text: How much extra friction may a legitimate user face when signing in?
context: A second step on every sign-in is strongest but costs users; asking only when something looks wrong costs far less.
options: only when the sign-in looks risky | on every sign-in | none, passwords only
---
id: delivery
text: How should a second-step code reach the user?
context: The channel decides what the service must integrate with; the service sends through a pluggable sender either way.
options: email | SMS | authenticator app
---
id: passwordless
text: Is replacing passwords with passkeys part of this request?
context: Passwordless is a much larger change than strengthening the password step and would be planned separately.
options: not now | yes, as the main goal
===END===
