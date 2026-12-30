# AGENTS.md: Triumph Test Gate

Instructions and invariants for agents implementing **Triumph Test Gate**.

---

## 1. Identity, Namespace & Clean-Room OSS Rules

- **Product Name:** `Triumph Test Gate`
- **Repository / Root Project Name:** `triumph-test-gate`
- **Maven Group:** `com.triumphinteractive.testgate`
- **Java / Groovy Base Package:** `com.triumphinteractive.testgate`
- **Gradle Plugin IDs:**
  - `com.triumphinteractive.test-gate` (core plugin)
  - `com.triumphinteractive.test-gate.spring-boot` (Spring Boot adapter)
  - `com.triumphinteractive.test-gate.grails` (Grails adapter)
- **License:** Apache-2.0 (include `LICENSE` and standard headers where appropriate).
- **Trademark hygiene:** Never put `Gradle`, `Spring`, `Spring Boot`, or `Grails` into the product name itself; use them strictly as descriptors (*"for Spring Boot and Grails"*) and adapter artifact suffixes (`test-gate-spring-boot`, `test-gate-grails`).
- **Clean-room open-source rule:** This repository must contain **zero proprietary business logic, private domain names, internal hostnames, private specs, or third-party proprietary code**. All fixture apps, policies, and test scenarios must be generic, synthetic, and safe to publish publicly on GitHub and the Gradle Plugin Portal.

---

## 2. Core Engineering Principles

1. **Fail closed everywhere.** Any ambiguity (unparseable file, missing baseline, stale or unsealed receipt, uncertain recording, modified build script, unmapped template, unknown file extension) must escalate to a **FULL** test run rather than silently skipping tests. An edited or deleted test is no ambiguity: the tests that the edit can affect run, and the plan, the verification, and the receipt warn that a person has to review it. `enforceAppendOnlyTestEdits = true` makes it a full run.
2. **Never contaminate production classpaths.** The engine and its libraries live in `testGateTools`, which only the engine process uses. The recorder (Java agent and JUnit Platform listener) lives in `testGateRuntime`, which is attached only to `Test` tasks and only while recording. Neither ever goes to `implementation`, `runtimeOnly`, or packaged jars/wars.
3. **Deterministic & reproducible outputs.** Every JSON artifact (shards, `graph.json`, `coverage.json`, `selection.json`, `receipt.json`, `killswitch.json`) must use canonical key ordering, sorted arrays, normalized forward-slash relative paths, and deterministic SHA-256 digests across Windows, Linux, and macOS.
4. **Gradle 9+ Configuration Cache clean from Day 1.** Never capture `Project`, `TaskContainer`, or mutable extensions inside task actions; use `Property`/`Provider`/`RegularFileProperty`/`DirectoryProperty` and value sources cleanly.
5. **No naive shortcuts on Groovy or Spring:**
   - Never join untyped Groovy call names against all class member names (`calls × members`); rely on typed ASM references, `dispatch` edges, recorded method entries, and explicit adapter edges.
   - Never assume `forkEvery = 1` to achieve Spring Boot coverage precision; keep shared contexts and separate boot windows from tests. Spring's own context cache is the authority: the recorder agent observes the calls to `loadContext` that Spring makes and does not mirror the cache.
   - Never use a class-level boot set. Spring creates every bean at boot, so each service edit would become a full run. The boot set stores methods.
   - Never let the edit of a view reach the boot set through its controller; use `route:controller-views/<controller>`. Views that did run at boot still run all tests of the test tasks that ran them at boot.
   - Never use JaCoCo for recording. It misses methods left by an exception before their first probe, and its reset can lose hits of other threads.
6. **Prove safety with automated tests & mutation kills.** Every safety claim must be backed by automated Gradle TestKit tests on real sample Java/Spring Boot/Grails apps AND a mutation-testing proof suite verifying that:
   - Scoped production mutants are caught red by the selected subset (`0` escaped mutants).
   - Boundary mutants (configuration, SQL and migrations, security, layouts, and changed boot methods that ran in every test task) escalate cleanly to `FULL`.

---

## 3. Repository Reading Order

Before writing code, read:
1. [`README.md`](README.md)
2. [`docs/MARKET-LANDSCAPE.md`](docs/MARKET-LANDSCAPE.md)
3. [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
4. [`docs/CONTRACTS.md`](docs/CONTRACTS.md), which wins where it differs from the architecture
5. [`docs/IMPLEMENTATION-PLAN.md`](docs/IMPLEMENTATION-PLAN.md)

---

## 4. Verification Bar Before Any Milestone Is Marked Done

- All unit tests pass (`./gradlew check`) with zero skipped assertions.
- Gradle TestKit functional tests pass across the target Gradle/Java matrix (including `--configuration-cache`).
- Spring Boot boot-isolation integration tests pass on Spring Boot 4.1 and 4.2 against a real multi-context `@SpringBootTest` fixture (covering shared context reuse, `@DirtiesContext` `BEFORE_*`/`AFTER_*`, LRU eviction, aborted `prepareTestInstance`, constructor injection, paused contexts, and background HTTP threads).
- Grails adapter integration tests pass against real Grails 8 and Grails 9 fixtures (covering precompiled GSPs via `views.properties`, `<g:render>`, TagLibs, `UrlMappings`, and boot-warmed vs. non-boot partials).
- Mutation-kill proof suite passes `100%` (every scoped mutant fails red under `SCOPED`; every boundary mutant escalates to `FULL`).
- No binary blobs or generated build outputs committed to Git.

---

## 5. Language Rule

- The published modules, their tests, the fixtures, the proof harness, and the build logic use only Java, Groovy, and Gradle with the Groovy DSL. No Kotlin (including `.kts`), JavaScript, Python, or shell files below `test-gate-*/`. `.github/scripts/check-languages.ps1` checks this.
- Published code is Java.
- Documentation and repository tooling are outside this rule and use the setup of Triumph Reload (Antora and PowerShell check scripts).

---

## 6. Writing Style

- Never use em dashes or en dashes, or HTML entities for them, anywhere: code, comments, docs, commit messages, UI strings. Use a regular hyphen, a colon, a comma, or parentheses. `.github/scripts/check-dashes.ps1` checks this.
- Never claim more than what a test in this repository proves. Say "target" until a test has verified a version, publish no number without its method and revision, and name known gaps.
