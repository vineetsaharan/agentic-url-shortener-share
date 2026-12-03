# AI usage log

Where AI-generated output was wrong, incomplete or needed correction, how it was caught, and what changed. Kept
honest on purpose: validating AI output is part of the work, and these entries are the evidence.

Format: **what was wrong**, **how it was caught**, **fix**.

## Baseline shortener service

1. **Missing `-parameters` compiler flag.**
   Generated build file imported the Spring Boot BOM but not its parent POM, so parameter names were not compiled in
   and every `@PathVariable` failed at runtime.
   *Caught by:* integration tests returning 500 for every redirect.
   *Fix:* `maven.compiler.parameters=true` in the parent POM.

2. **Executable jar was never built.**
   The same missing parent POM meant the Spring Boot `repackage` goal was not bound; `mvn package` produced a 0.1 MB
   library jar that could not run.
   *Caught by:* actually starting the packaged jar for a smoke run (the tests all passed without it).
   *Fix:* bind `repackage` explicitly in the service POM.

3. **Validation errors lost their response body.**
   The exception handler tried to set a header on a read-only `HttpHeaders.EMPTY` that Spring passes for validation
   errors; Spring swallowed the failure and fell back to a bare 400 with no body.
   *Caught by:* two failing API tests, then a throwaway probe test that printed the full exchange.
   *Fix:* copy headers into a mutable instance before changing them.

4. **Analytics query used a reserved word.**
   `SELECT ... AS day ... ORDER BY day` is invalid on H2. Passed review by eye; failed on first execution.
   *Caught by:* integration test returning 500.
   *Fix:* order by the expression instead of an alias.

5. **Actuator endpoints unreachable by monitoring.**
   The API security chain covered the management port too, so health and metrics returned 401.
   *Caught by:* smoke run of the real jar, then a dedicated test.
   *Fix:* a separate, higher-priority security chain scoped to actuator endpoints. A test also proves the same paths
   are not served on the public port.

6. **A metric silently renamed.**
   Counter `shortener.urls.created` is exported by Prometheus as `shortener_urls_total` because `_created` is a
   reserved suffix. A dashboard built on the intended name would have shown nothing.
   *Caught by:* a test asserting the exported metric names.
   *Fix:* renamed to `shortener.urls.shortened`.

7. **Two of my own tests were wrong.**
   They advanced the fake clock by an hour or a day and then reused a 15-minute token, so they got 401. An unauthenticated
   `PUT` was expected to return 405 but correctly returned 401 first.
   *Caught by:* failing tests; the product behaviour was right, the test setup was not.
   *Fix:* log in again after moving the clock; authenticate the 405 test.

8. **`String.repeat()` inside annotation values** does not compile (annotation values must be constants).
   *Caught by:* compiler. *Fix:* moved the length-boundary cases into ordinary test methods.

## Replay and demo

11. **The project's own guardrail objected to the project's own code.**
    Replaying the real shortener through the policy engine flagged `ClickStore`: a SQL statement split across two
    string literals joined with `+` matches the "SQL built by string concatenation" rule. It was harmless (no variables),
    but the rule cannot tell, and a text block is clearer anyway.
    *Caught by:* the test that runs the standard policy over the real source tree.
    *Fix:* use a text block. The rule is deliberately a cheap first filter; the cost of its false positives is recorded here.

12. **A wrong expectation about who needs approval.**
    The replay test assumed four steps would need a human. Five did: the test step too, because its auth tests sit in an
    `auth/` package and the change-control rule is path-based. The behaviour was reasonable, the expectation was not.
    *Caught by:* the failing test. *Fix:* assert the five and explain why in the test.

13. **Drift between the code and the workflow is now an error.**
    The first design had no check that every source file belonged to some agent's write grant. A file nobody may write now
    fails the replay with a message naming it, and a test asserts the grants cover the whole tree exactly once.

## Brownfield and ambiguous scenarios

14. **A guardrail flagged valid test code, and my first fix was too aggressive.**
    The new login tests were blocked as "containing a payment card number". The culprit was an all-zero dummy UUID, which
    passes the Luhn checksum. The rule was wrong, not just the data. My first fix required four distinct digits, which silently
    stopped flagging the documented test card `4111 1111 1111 1111` (two digits).
    *Caught by:* the brownfield run (first), then an existing test (second).
    *Fix:* ignore UUID-shaped tokens and numbers made of one repeated digit only; added a regression test covering both directions.

15. **Configuration binding failed once a second constructor existed.**
    Adding a convenience constructor to the `Auth` settings record, so older code kept compiling, made Spring Boot unable to choose
    which one to bind through ("wrong number of arguments: 0 expected: 7"). Every Spring test failed.
    *Fix:* name the binding constructor explicitly.

16. **The code analyzer under-reported what depends on what.**
    Two defects, both found by running it on the real code rather than a toy: a nested type imported by itself (`UrlDtos.CreateUrlRequest`)
    was not traced back to its owning class, and an unqualified call to a statically imported helper (`createCode(...)`) was not counted
    as a use. The second one hid the fact that the URL and analytics API tests sign in through the login endpoint, so the impact
    report understated the regression exposure of an authentication change.
    *Caught by:* tests asserting known facts about the real v1 code. *Fix:* resolve imports by their last segment; count unqualified calls.

17. **Placeholder code in my own first draft.**
    The impact analyzer contained a dead `removeIf` and an empty helper left from thinking aloud. Removed during self-review, before any test ran.

18. **A tool added a byte-order mark and broke compilation.**
    Rewriting a file with PowerShell's `Set-Content -Encoding utf8` inserted a BOM; `javac` rejected it. The same mistake had earlier slipped into
    a committed sample document.
    *Caught by:* the compiler; then a scan of the whole repository. *Fix:* write files without a BOM and keep the scan in mind.

19. **A test asserted the wrong reason for a failure.**
    A contrived test where two steps fail in parallel asserted the run's headline reason, but that is whichever failed first. The refusal it
    was checking is recorded against the right step in the audit log, so the test now asserts there.

20. **A flaky test pointed at a real robustness bug.**
    `CommandBuildRunnerTest` failed one run in three on Windows. The cause was not the test: after killing a timed-out build, the
    temporary output file was still held by the dying process, and deleting it threw, replacing a perfectly good "timed out" result with
    a crash. Killing only the direct process also would have left Maven's forked test JVM running.
    *Caught by:* running the suite three times in a row instead of once. *Fix:* kill descendants too, read and delete the output
    best-effort so cleanup can never destroy a computed result.

## REST API and dashboard

21. **A safe-stop could be ignored for the whole approval timeout.**
    In the engine written earlier, stopping a run set a flag, then cleared the broker of waiting requests. A node that moved to
    "awaiting approval" in between filed its request after the clear and waited out the full timeout (30 minutes by default) with
    nothing left to release it. Never seen in the console runs; the API tests hit it intermittently.
    *Caught by:* an API test timing out, then reading the audit log, where `SAFE_STOP` came before the `APPROVAL_REQUESTED` it should have
    prevented and `RUN_FINISHED` came exactly 60 s (the test's timeout) later. *Fix:* check the flag again after filing the request (it is
    set before the clear, so one of the two always sees it); the same for questions. A regression test triggers the stop at the exact
    moment between deciding to ask and asking, and failed before the fix.

22. **Relative folders resolved against the web server's scratch directory.**
    `orchestrator.repository: .` was bound as a `Path`, and Spring converted it as a resource inside the servlet container, giving
    Tomcat's temporary folder. Every run failed at start. Tests passed because they used absolute paths.
    *Caught by:* starting the real jar and clicking Start run in the browser. *Fix:* hold folders as text and resolve against the working
    directory; a test pins the behaviour.

23. **A blanket error handler turned "not found" into a server error.**
    Any exception not matched became a 500, including the static-file miss for `/`, wrong HTTP methods and malformed parameters.
    *Caught by:* opening the dashboard URL. *Fix:* extend Spring's problem-detail base handler so request errors keep their own status;
    only unexpected exceptions are 500. Test added.

24. **The dashboard page never loaded.**
    `toObservable` was called inside a `switchMap` callback, outside Angular's injection context, so the run page threw on first render.
    *Caught by:* the component tests (9 failures, all the same cause). *Fix:* create the observable in the constructor.

25. **A new file in `specs/` broke a scenario.**
    Putting the orchestrator's own API contract in `specs/` made every brownfield and ambiguous run fail, because the replay treats that folder
    as the shortener's complete set of files. *Caught by:* the API tests. *Fix:* the contract lives in `orchestrator-api/specs/` (D26).

## CI and load test

26. **The load test crashed on a library version clash.**
    The load-test module inherited the root POM, which imports the Spring Boot dependency list; that pins an older Netty than Gatling needs
    (`NoClassDefFoundError: io/netty/channel/IoOps`). *Caught by:* the first real run. *Fix:* the module has no parent and says why.

27. **Two guesses at library APIs were wrong.** I first wrote Gatling's set-up hook as a call with a method reference; the library
    wants an overridden method. And a custom Karma config silently dropped the Jasmine framework, so every test failed with
    "describe is not defined". *Caught by:* the compiler and the first run of each. *Fix:* the documented forms.

28. **A workflow I wrote interpolated user input into a shell command.**
    The manual-run inputs were substituted straight into the `run:` text, which is the standard way to get script injection in GitHub
    Actions. *Caught by:* re-reading my own workflow before committing. *Fix:* pass them through the environment and require plain numbers.

29. **The assertions had never been seen to fail.** A passing gate proves little, so the run was repeated with an impossible threshold
    (redirect p95 under 1 ms): the build failed with exit code 1 and the message named the assertion.

30. **The Windows load-test launcher broke with exactly one argument.**
    `$quoted = $args | ForEach-Object {...}` yields a bare string for one argument, and splatting a string passes its characters one by one,
    so Maven received `- D d u r a t i o n ...`. Worked with two arguments, which is all I had tried. *Caught by:* using it with one
    argument while testing a dependency update. *Fix:* wrap the pipeline in `@()`.

## Agents and orchestrator

9. **Unreachable branch written and then removed.**
   A "cascade when an output is revised" path in the engine could not be reached, because staleness already propagates
   to every downstream node. Noticed while trying to write a test for it; deleted rather than shipped untested.

10. **A test that did not test what its name claimed.**
    The "release blocked when evidence is missing" test would have failed earlier, on a missing agent input, and never
    reached the evidence gate; the node also ended FAILED rather than CANCELLED as first asserted.
    *Caught by:* reading the test against the workflow before running it. *Fix:* omit the test plan instead, so the
    gate itself is what fails.

## Run persistence and resume

31. **I wrote the endpoint before the contract.** `POST /api/runs/{id}/resume` was built first and `orchestrator-api.yaml` updated
    afterwards, against this repo's own spec-first rule. *Caught by:* re-reading the working rules before committing. *Fix:* the spec was
    updated in the same change, and this is recorded because the order, not the result, was the failure.

32. **A test expectation that contradicted the engine.** The restart test asserted the remembered plan still had `PENDING` steps. A
    safe-stop cancels every unfinished node, so none are pending and the correct states are `SUCCEEDED` and `CANCELLED`. *Caught by:* the
    test failing with the actual states in its message. *Fix:* the test, not the code; the behaviour was right.

33. **I misread a noisy failure as a hang.** A Maven run printed hundreds of response bodies and exited non-zero, and my first
    reading was a stuck run. The run had progressed to STOPPED; the output was the HTTP test client echoing every poll, and the real
    failure was one assertion. *Caught by:* sending the output to a file and reading the assertion message. *Fix:* none needed in code;
    the habit is to read the failure message before theorising.

34. **Using `rollback` as the signal for crash recovery would have been wrong.** My first design re-ran a node's rollback before re-running it
    after a crash. `build-and-test`'s rollback restores the state from before `assemble`, so doing that on a crash would have erased
    work the run had already finished. *Caught by:* reading what the existing rollbacks actually restore before relying on them.
    *Fix:* a separate `safeToRerun` marker, with the rule that an interrupted node that has a rollback and is not marked is refused.

35. **Tests that passed first time were not trusted until they could fail.** The crash-and-resume tests all passed on the first run.
    Each asserts a specific count (`ATTEMPT_STARTED` for a finished node stays 1, for the interrupted node becomes 2) and the refusal
    tests assert the audit log gained no `RUN_RESUMED`. To check they can fail, the line that restores finished nodes was removed: 2 of
    the 8 engine tests failed (the "no repeated work" count and the plan-growth replay). The line was put back.

## Gateway

36. **`String.valueOf(exchange.getAttribute(...))` compiled and then crashed.** `getAttribute` is generic, so the compiler chose the
    `valueOf(char[])` overload and the cast failed at run time, inside the error handler itself. Every upstream failure turned into a
    plain 500 instead of the intended 502 or 504. *Caught by:* three failing error-path tests and the stack trace in the log, which named the
    line. *Fix:* assign to a typed `Object` first. Worth remembering for any generic getter passed straight to an overloaded method.

37. **A duplicated response header that only the real services showed.** Both the gateway and the shortener set `X-Correlation-Id`, so
    callers got `id,id`. The fake shortener in my tests did not echo the header, so 39 green tests missed it. *Caught by:* running the
    real shortener and gateway together and reading the headers. *Fix:* the fake now echoes the header like the real one, a test
    reproduced the duplicate, and the header is set again just before the response commits.

38. **A PowerShell file rewrite added a byte-order mark.** I tried to insert a section with `Set-Content`; the pattern did not match
    (the file uses CRLF), so nothing was inserted, but the rewrite still put a BOM at the start of the file. *Caught by:* checking
    `git diff --stat` and the first bytes after the insert seemed to have no effect. *Fix:* restored the file with Git and made the
    change with the Edit tool. Lesson: edit files with the edit tool, and verify an insert actually landed.

39. **Global filters would have left a hole.** My first design put the rate limit and correlation id in Spring Cloud Gateway global
    filters. Those only run for requests that match a route, so a flood of requests for paths that do not exist would have bypassed the
    limit and carried no correlation id. *Caught by:* reasoning about what "matches no route" does before writing the tests. *Fix:*
    plain WebFilters, with a test that a stream of non-existent paths is limited.

40. **The short links pointed past the gateway.** Running the real pair showed `short_url` coming back as `http://localhost:8080/...`,
    the shortener's own port, because the shortener builds links from `SHORTENER_BASE_URL`. Configuration rather than a code bug, but
    nothing in the code or tests could have shown it. *Fix:* documented in the README run instructions and in D35 to D42.

41. **I called the persistence push green without looking at CI.** My own full build passed, I pushed, and I moved on. The Linux run for that
    push had failed on `RunApiTest.theApproverIsTheAuthenticatedReviewerWhateverTheBodySays`: it reads the audit log immediately after the
    API answers 204, but 204 means the decision was handed to the engine, which files `APPROVAL_GRANTED` a moment later on its own thread.
    A race in an existing test that a slower runner exposed; I have not shown that my changes did not make it likelier. *Caught by:* checking
    the run list before reporting on the gateway push. *Fix:* the test waits for the event (the only test in the class that reads events right
    after a decision). The habit that was missing: look at CI before saying a push is clean.

42. **A spoofable header, found by writing the documentation and not by any test.** The shortener reads the visitor's country from
    `X-Country-Code`, "set by the edge", and uses it for click analytics and for the new-country signal in risk-based sign-in. The gateway
    I had just written forwarded that header untouched, so any client could forge its country and either skew analytics or make a risky
    sign-in look familiar. All 40 gateway tests and a run of the real services passed, because none of them sent that header. *Caught by:*
    describing the trust boundaries in ARCHITECTURE.md and asking, for each header the shortener believes, who sets it. *Fix:* the gateway
    drops any client-supplied value and sets it only from a source the operator names, if it looks like a country code (D43). Both new
    tests fail when the fix is removed.

43. **The setup guide I had just written failed on its first real use.** Following it on a fresh clone, `scripts\run-scenario.cmd` stopped at
    once with "'mvnw.cmd' is not recognized". The machine has `NoDefaultCurrentDirectoryInExePath` set (a Windows hardening setting), under which a bare
    `mvnw.cmd` is not looked for in the current folder; the script used the bare form, and it had only ever been run from a working tree where
    something else made it work. The same clone also showed `mvnw` arriving with Windows line endings, which breaks it under bash. *Caught by:*
    doing what the document says on a clean copy instead of trusting it. *Fix:* the script calls the wrapper by full path, and a
    `.gitattributes` pins LF for shell scripts and CRLF for batch and PowerShell scripts. A second clean-clone run then passed.

## CI: coverage and security scanning

44. **The dependency versions I chose at the start had known vulnerabilities, and nothing had ever checked.** Spring Boot 3.5.0 and the
    PostgreSQL driver 42.7.5 were picked from memory when the project began and never reviewed against advisories. The first run of the new
    scan reported five fixable HIGH findings (two actuator authentication bypasses, three in the driver). *Caught by:* adding the scan
    and reading its output instead of assuming it would be clean. *Fix:* Boot 3.5.16 and driver 42.7.14, then the full build, scenario
    replays included. My first instinct for the driver, a version property, would have done nothing: this project imports Boot's list as a BOM
    instead of inheriting its parent, and a BOM import ignores such properties. Reading what Boot 3.5.16 manages showed that it still pins an
    older, flagged driver, so the version is declared in `dependencyManagement` ahead of the import.

    **The scan itself was wrong the first time, and said so only in a warning line.** I had it read the pom files. It logged "Dependency version
    cannot be determined" and reported 5 advisories; one module showed zero findings although it used the same libraries that were
    flagged in two others. Run against the resolved dependency tree on the old versions, the scan reports 68 findings (13 CRITICAL). *Caught
    by:* asking why a module with the same dependencies was clean, then reading the log for the warning. *Fix:* the Java dependencies are
    now scanned from a CycloneDX bill of materials produced by Maven, compared against the real jar, and the scan was shown to fail on a
    throwaway branch with the old versions. A "no findings" result is only as good as the list of things it looked at.

    **Fixing the first five did not make the code clean.** The corrected scan then reported 20 more on the same fixed Boot version. Four
    libraries (Jackson, Netty, Tomcat, Bouncy Castle) had newer patch releases and are now pinned. Three CRITICAL Spring Framework advisories
    are fixed only in Spring Framework 7, so they cannot be fixed on this line: I read the advisories, searched the sources for each affected
    feature (none is used), and recorded them as accepted exceptions with a reason and an expiry date instead of turning the check off.
    That reachability judgement is mine, not verified by anyone else, and the docs say so.

45. **The usual way of wiring JaCoCo would have broken the brownfield replays.** The standard setup edits every module's `argLine`. One of
    those poms, `shortener-service/pom.xml`, is compared byte for byte by the replay tests, so the standard setup would have meant changing
    that file, its frozen baseline copy and the sandbox scaffold, to add a CI feature. *Caught by:* reading the poms and the other session's
    earlier warning before editing. *Fix:* the agent is attached through the test JVM's environment from a profile in the parent pom (D44),
    and the coverage was shown to be recorded for that module.

46. **A script that worked on Windows failed on Linux.** The coverage summary step failed with "Permission denied" in CI: Git on Windows
    records new files as non-executable. The build, 595 tests and the coverage floor had all passed in the same job. *Caught by:* the CI run
    on the pull request, which is why the change went through one. *Fix:* the workflow calls `bash scripts/...` and the file's mode is set.
    The setup guide's earlier lesson repeated: what runs from a Windows working tree proves little about what a Linux runner will do.

47. **Records I wrote claimed to be immutable and were not.** This repository's own rules say "immutable DTOs (records)", but 36 collection
    fields across the report, metrics, impact-analysis, API response and configuration records stored and returned the list or map they were
    given, so whoever built one could change it later and whoever read it could change it for everyone. The 188-finding first run of the
    static analysis showed it (72 findings, each field reported twice); the 595 Java tests had never noticed. *Fix:* defensive copies in the
    constructors, with a test per area. One trap avoided on the way: `Map.copyOf` would have fixed the immutability and silently
    scrambled the order of maps whose order appears in reports and JSON, so the copies keep the order given. Another: a request record
    whose map may legitimately be null (a missing `answers` field) must stay null, or a 400 becomes a crash.

48. **A character that merely looks like a letter stopped a run.** The console reviewer compared typed commands with `equalsIgnoreCase`,
    and Java treats the Unicode long s (`ſ`, U+017F) as equal to `s`, the stop command. The finding sat among dozens of low-priority
    notes; reading each instead of excluding the category is what turned it up, and a five-line program confirmed it before any fix. *Fix:*
    lower-case once with `Locale.ROOT` and compare exactly, with a test that fails if the old comparison comes back (checked). The same
    run also found default-locale case conversion in three places, an unread field, two identical `switch` arms, and two background tasks
    started with `submit`, whose result, and any error in it, was thrown away.

49. **My first triage script would have misled me.** It looked up each flagged class in the source to see whether a defensive copy existed,
    but the class names came back empty, so every field printed "source not found" and then "0 protected". Taken at face value that said the
    code had no protection anywhere. *Caught by:* the output not matching what I had read in the source an hour earlier. The corrected run
    agreed with SpotBugs, which only reports unprotected fields.

50. **A fix that did nothing, caught because I tried to break it.** A gateway test failed on the CI runner (not locally) with "Timeout on
    blocking read for 5 seconds": the test client's default limit, hit by the one-time cost of the first request through a freshly
    started gateway on a slow runner with the coverage agent attached. My first fix, a `spring.test.webtestclient.timeout` property,
    looked right and is documented. Setting it to 1 millisecond to confirm it bites left every test green, so it did nothing. The
    `@AutoConfigureWebTestClient(timeout = ...)` annotation did (the same 1 ms made 18 of 19 tests fail), and is now on every gateway
    test class at 30 seconds. Repeating the class six times locally with coverage on showed no slow outlier, which is why this is
    treated as cold-start cost and not a hang. The lesson is the earlier one again: a setting is not working until it has been seen to
    change something.

51. **A pin that hid a defect.** On the Boot 4 spike every insert into the orchestrator's `runs` table failed with "Check constraint
    invalid". Pinning H2 to the older 2.3.232 made all tests pass, and I reported that as the finding. Left like that, the pin would have
    stayed in the build with no explanation, and the real defect, which is in our own schema, would have been hidden until someone
    upgraded H2. *Caught by:* treating "passes with the old version" as a symptom and asking why. A 40-line program against plain H2
    reproduced it with no Spring or Flyway: a `CHECK (col IN (a, b))` fails on any connection other than the one that created it. *Fix:*
    migration V2 recreates the three constraints as `= ANY (ARRAY[...])`, the pin is removed, and a new test checks that the database still
    rejects unknown values (it fails 18 of 19 journal tests when V2 is taken away, so it does guard the fix).

52. **Counts in my own write-up were wrong.** The first draft of `docs/BOOT4_MIGRATION.md` said five classes inject the Jackson 2
    `ObjectMapper` and that 11 test classes needed new imports, and described the gateway tests as using mocked upstreams. I had not
    counted or checked; the real figures were four main classes, 12 test classes, and I did not know how the upstreams were set up.
    *Caught by:* re-reading the draft against the file lists before publishing it. *Fix:* the numbers were corrected and the unchecked
    claim was dropped. A number in a document should be one I counted.

53. **A wait that waited for nothing.** After merging the Boot 4 pull request I started a background command to wait for CI on `main`
    and told the user I would report if it failed. The command looked up the run IDs a moment after the push, before GitHub had
    registered the runs, found none, looped over nothing and exited 0, which the harness reported as "completed". Read at face value that
    would have meant "CI passed". *Caught by:* opening the output file, which was empty, and asking GitHub for the runs directly: both
    were still in progress. *Fix:* the user was told the first wait had checked nothing, and a second wait was started on the two run IDs
    by number; both exited 0 (success) and were confirmed with a run listing. A wait that exits 0 proves only that it ended.

54. **Tests that passed for the wrong reason, and a wrong first diagnosis.** The PostgreSQL versions of the orchestrator's REST tests are
    subclasses of the H2 ones. All 18 passed, but took 650 seconds against about 20 on H2. My first explanation was slow commits in
    Docker; a measurement (about 1 ms per commit, with or without fsync) showed that was wrong. A thread dump showed the engine waiting
    on `CommandBuildRunner`, a real Maven build: the base class replaces the build with a fake through a nested `@TestConfiguration`,
    and Spring does not carry a nested configuration over to a subclass (its own warning said so, and I had not read it). So every run
    in the subclass did a real build, and the tests passed anyway. *Caught by:* treating "passes, but 30 times slower" as a finding and
    taking a dump instead of accepting the first story. *Fix:* the subclasses import the fake build by name, and the same 18 tests now
    take seconds. The lesson is the same as entry 51: a passing run with an unexplained difference is not yet a result.

55. **Container images that did not hold what the code needs.** The first Dockerfile for the orchestrator copied the parent pom, the
    Maven wrapper script, the baseline, the API contract and the docs, because that is what I judged the scenarios would read. I had not
    read `WorkspaceScaffold` or `BrownfieldReplay`. The scaffold copies `mvnw.cmd` unconditionally, and the brownfield scenario compares
    the live `shortener-service` with the baseline, so with that module missing every file looked deleted. Every run ended in `ERROR`
    ("The run could not be executed"). Separately, the ignore rule `data` matched only at the top level, so a local H2 file under
    `shortener-service/data` was copied into the image. A third slip: error text in the Compose file contained a colon and a space, which
    YAML reads as a new key. *Caught by:* running the real flow in the container and reading the stack trace (twice), listing the image's
    contents, and `docker compose config`. *Fix:* both files and the live module are copied from the build context, the ignore rules match
    at any depth, and the messages are quoted. The mistake was reasoning from what seemed necessary instead of reading what the code asks for.

56. **"Healthy" and a log line are not a working service.** Grafana reported healthy and its log said "Plugin registered" for Prometheus,
    yet every query through it answered "Plugin not registered": I had made every service's root file system read-only, by pattern, and
    Grafana's data source plugin cannot start under that. Separately, my first test of the `TargetDown` alert ended with the alert still
    *pending* when I restarted the service, and I almost reported it as working. *Caught by:* asking Grafana to run a query instead of
    stopping at its health check, then removing one restriction at a time in a throwaway container (only `read_only` broke it); and
    noticing I had never seen the state `firing`, then waiting 92 seconds until I had. *Fix:* Grafana alone is not read-only, with the
    reason written next to it, and the docs say that only one of the six alert rules has been seen to fire.

57. **False alarms from my own test scripts.** On Windows PowerShell 5.1, arguments to `curl.exe` lose their double quotes (so JSON
    bodies and Prometheus queries arrived malformed, giving a 400 and "status=error"); `ConvertFrom-Json` turns an array into one object;
    a helper function returned its printed lines into the variable it was assigned to, so nothing showed; the search path was reset between
    calls so `docker` was "not found"; a 302 raised an exception. Several times a failure was in the script and not in the system, and once
    a background wait exited 0 having checked nothing. *Caught by:* distrusting a result I could not explain and repeating it a second way
    (bodies and queries read from files, plain-text parsing, Git Bash, asking GitHub for the runs directly). *Fix:* those habits, and
    reading each run's conclusion back from GitHub by run ID instead of trusting an exit status.

58. **A reviewer tour that told people to expect the wrong thing.** The five-minute tour in `FINAL_SUMMARY.md` said that in the
    ambiguous scenario you "read the three added steps before approving them". The plan actually grows by eleven steps (the whole
    brownfield plan; three steps exist at the start, fourteen in all). I had written the line from memory of the scenario's first
    three steps and no test or earlier read-through checked it. *Caught by:* drafting the cover note and checking each number
    against the sample report's plan table before repeating it. *Fix:* the tour says eleven; the submission notes cite the sample.

59. **A race in safe-stop that passed dozens of CI runs and failed once.** The engine's safe-stop set a flag, released a waiting
    approval, and only then cancelled the unfinished nodes. Releasing the approval, or a running node noticing the flag, could let
    another thread end the run and take its report before the cancelling had happened, so the report could show a node as still
    waiting and the cancellation was audited after the run had finished. The window is a few microseconds, and the one test that
    came near it (`operatorSafeStopReleasesAWaitingApprovalAndCancelsUnfinishedWork`) passed every time until the first CI run on a
    newly created copy of the repository failed on it and passed on re-run. *Caught by:* not accepting "flaky": reading the stop path,
    forming the theory above, then forcing the order in a scratch copy with a 200 ms pause between the two steps, which gave the
    identical failure, while the same test without the pause passed. *Fix:* `stop` signals when it has finished and the report waits
    for that signal (a signal, not a lock, because listeners run under the run's own lock; DECISIONS D66), with a test that holds the
    stopping thread inside the audit write so the order is forced. Checked with the pause on the fixed code: the original test passes.
    The original private repository, which has the same code, still contains the race.
60. **History declared clean, then not re-checked after a merge.** The assistant reported that a copy prepared for sharing held no
    personal email address in any commit. A later squash merge made through GitHub recorded the account's personal address as the
    commit's author, so the report stopped being true and nobody noticed. *Caught by:* listing every author on every ref before
    publishing, not only searching file contents. *Fix:* publish a single snapshot commit made with a no-reply address. A claim about
    history holds only until the next commit.
61. **"Written by hand" for code an AI assistant wrote.** `FINAL_SUMMARY.md` section 2 and decision D4 said the baseline shortener was
    written by hand, while section 7 of the same summary says an AI assistant wrote most of the repository. What was meant is that no
    agent produces it during a run. *Caught by:* re-reading the two sections side by side before publishing. *Fix:* both now say it was
    written in advance with an AI coding assistant.
62. **"Sandbox" read as protection it does not give.** `TESTING.md` said the risk of building agent-written code was covered by the
    sandbox, and `ARCHITECTURE.md` said agents could not touch anything outside it. The workspace only contains where agents' files
    are written; the Maven build runs that code with the same access as the program that started it. *Caught by:* reading the build
    runner while estimating what a live model would need. *Fix:* the documents now say it is a folder, not a security boundary, and
    list the missing isolation as a limitation. No code changed.
63. **A latency figure that could not be true.** "End-to-end latency excluding time waiting for humans" added up every step's
    approval wait and subtracted the sum from the run's duration. Steps wait side by side, so a run with three approvals open at once
    reported 0.0 s although its build alone took about 28 s. Time spent answering questions was not subtracted at all. The unit test
    had only one approval, and the sample runs approve automatically. *Caught by:* the owner running the greenfield scenario by hand
    and reading the report. *Fix:* only the time when something waits for a person and no step is working is subtracted, with three
    tests (overlapping approvals, work continuing beside an approval, questions) that failed before the change.
64. **An approval given before it was asked.** The console reviewer read whatever line was waiting in the keyboard buffer, so an `a`
    typed while a build was running approved the next request unseen, under the person's name. Every test supplied all keystrokes in
    advance, so the tests relied on exactly the behaviour that was wrong. *Caught by:* the owner running the brownfield scenario by
    hand; the audit log showed release readiness approved 0.04 s after it was requested. *Fix:* complete lines typed before a prompt
    are discarded and the person is told; three tests with a keyboard that types before or after the prompt, two of which failed
    before the change, and a check on a real Windows console.
65. **A report naming a file that the run did not write.** The run report always said generated files were listed in
    `assembly-manifest`; change scenarios write `change-manifest`. *Caught by:* reading the same brownfield report. *Fix:* the report
    names the manifest the run actually stored, with a test.
66. **A fix pushed to `main` without the static analysis.** The assistant ran the full build for entry 64's fix but not the
    `static-analysis` profile that CI also runs, and pushed; SpotBugs rejected reading lines only to count and drop them, and CI was
    red on `main` for that commit. *Caught by:* watching the CI run. *Fix:* drain character by character; run the same two commands
    CI runs before pushing, not only the first.
67. **Security checks that read a different address from the router.** The orchestrator's token filter and the gateway's token and
    rate-limit filters compared the raw request path, while routing matches the decoded one. `/%61pi/runs` was answered without a
    token, and `/%61uth/login` escaped the sign-in rate limit. `TESTING.md` even said the filter had been checked against the code and
    covered `/api/` in full; every test spelled each address the ordinary way. *Caught by:* reading around an unrelated CodeQL
    finding after publication, then trying encoded addresses against running servers. *Fix:* match with the router's own path
    handling; tests for each filter that failed first. Published code carried the flaw for a short time; nothing was deployed.
