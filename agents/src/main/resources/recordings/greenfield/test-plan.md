===ARTIFACT: docs/test-plan.md===
# Test plan

## Strategy
Tests are written from the requirements and the API contract, then run against the assembled code.

| Level | What it covers | Where |
|-------|----------------|-------|
| Unit | Code generation (uniqueness, width, block allocation, concurrency), URL and alias validation, password policy, resolver cache behaviour, click recorder back-pressure | `CodeGenerationTest`, `UrlValidatorTest`, `PasswordPolicyTest`, `UrlResolverTest`, `ClickRecorderTest` |
| API (MockMvc) | Every endpoint, status code and error shape, ownership rules, token validation, lockout | `UrlApiTest`, `AuthApiTest`, `AnalyticsApiTest` |
| Real server | Actual HTTP: 302 and `Location`, management port separation, problem+json on 404 | `ManagementPortTest` |
| Schema | Migration applies, sequence step equals the block size, unique index enforced by the database | `ShortenerApplicationTests` |

## Traceability
| Acceptance criterion | Tests |
|----------------------|-------|
| AC-1 create and redirect | `UrlApiTest.anonymousCallerShortensAUrlAndTheCodeRedirectsToTheOriginal`, `ManagementPortTest.aRealServerAnswersTheRedirectWith302AndTheOriginalLocation` |
| AC-2 duplicate alias | `UrlApiTest.takenAliasIsRejectedWith409AndTheOriginalLinkIsUntouched` |
| AC-3 expiry, including cached links | `UrlApiTest.linkWorksUntilItsExpirationThenAnswers410EvenFromTheCache`, `UrlResolverTest.aCachedLinkStopsBeingServedTheMomentItExpires` |
| AC-4 unknown code | `UrlApiTest.unknownCodeIs404AsProblemJson` |
| AC-5 invalid input | `UrlApiTest.unsafeOrMalformedLongUrlsAreRejected`, `UrlValidatorTest` |
| AC-6 ownership | `UrlApiTest.onlyTheOwnerCanDeleteAndDeletionStopsTheRedirect`, `AnalyticsApiTest.onlyTheOwnerMayReadAnalytics` |
| AC-7 lockout and uniform failures | `AuthApiTest.repeatedFailuresLockTheAccountThenItRecoversAfterTheLockDuration`, `AuthApiTest.wrongPasswordAndUnknownUserGetTheSameResponseSoUsernamesCannotBeProbed` |
| AC-8 analytics totals and drops | `AnalyticsApiTest.ownerSeesTotalsByCountryAndByDay`, `ClickRecorderTest.aFullQueueDropsClicksInsteadOfBlockingTheCaller` |
| AC-9 no personal data in clicks | `AnalyticsApiTest.referrerIsReducedToItsHostAndNoPersonalDataColumnsExist` |

## Determinism
A movable clock replaces real time for expiry, token lifetime and lockout. No test sleeps to wait for time to pass.
The only waits are bounded polls for the background click worker.

## Not covered by these tests (known gaps)
- Latency under load (NFR-2). Needs a Gatling run against a deployed instance; recorded as a follow-up.
- PostgreSQL. The schema is written to be portable but the suite runs on H2 in PostgreSQL mode.
- Multi-instance behaviour (cache staleness, sequence blocks across instances) beyond the allocator unit tests.
===END===
