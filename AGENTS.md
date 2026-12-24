# AGENTS.md — Triumph Test Gate

Instructions and invariants for agents implementing **Triumph Test Gate**.

---

## 1. Identity, Namespace & Clean-Room OSS Rules

- **Product Name:** `Triumph Test Gate`
- **Repository / Root Project Name:** `triumph-test-gate`
- **Maven Group:** `com.triumphinteractive.testgate`
- **Java / Groovy / Kotlin Base Package:** `com.triumphinteractive.testgate`
- **Gradle Plugin IDs:**
  - `com.triumphinteractive.test-gate` (core plugin)
  - `com.triumphinteractive.test-gate.spring-boot` (Spring Boot adapter)
  - `com.triumphinteractive.test-gate.grails` (Grails adapter)
- **License:** Apache-2.0 (include `LICENSE` and standard headers where appropriate).
- **Trademark hygiene:** Never put `Gradle`, `Spring`, `Spring Boot`, or `Grails` into the product name itself; use them strictly as descriptors (*"for Spring Boot and Grails"*) and adapter artifact suffixes (`test-gate-spring-boot`, `test-gate-grails`).
- **Clean-room open-source rule:** This repository must contain **zero proprietary business logic, private domain names, internal hostnames, private specs, or third-party proprietary code**. All fixture apps, policies, and test scenarios must be generic, synthetic, and safe to publish publicly on GitHub and the Gradle Plugin Portal.

---

## 2. Core Engineering Principles

1. **Fail closed everywhere.** Any ambiguity—unparseable file, missing baseline, stale/unsealed receipt, interrupted Spring context preparation, modified build script, unmapped template, unknown file extension, weakened test assertion—must escalate to a **FULL** test run rather than silently skipping tests.
2. **Never contaminate production classpaths.** Runtime instrumentation helpers (ASM, JaCoCo runtime bridge, JUnit/Spock listeners, `ContextCacheMirror`) must live in dedicated, isolated Gradle configurations (`testGateTools`, `testGateRuntime`) attached strictly to test tasks, never to `implementation`, `runtimeOnly`, or packaged jars/wars.
3. **Deterministic & reproducible outputs.** Every JSON artifact (`graph.json`, `coverage.json`, `selection.json`, `receipt.json`, `killswitch.json`) must use canonical key ordering, sorted arrays, normalized forward-slash relative paths, and deterministic SHA-256 digests across Windows, Linux, and macOS.
4. **Gradle 9+ Configuration Cache clean from Day 1.** Never capture `Project`, `TaskContainer`, or mutable extensions inside task actions; use `Property`/`Provider`/`RegularFileProperty`/`DirectoryProperty` and value sources cleanly.
5. **No naive shortcuts on Groovy or Spring:**
   - Never join untyped Groovy call names against all class member names (`calls × members`); rely on ASM `ClassRemapper` type/owner references + explicit adapter edges.
   - Never assume `forkEvery = 1` to achieve Spring Boot coverage precision; preserve shared-context speed via `ContextCacheMirror` + `@DirtiesContext` + LRU + between-test isolation.
   - Never allow a non-boot controller partial/template edit to cascade through controller `<clinit>` into `bootSet`; use virtual route indirection (`route:controller-views/<controller>`) while keeping genuinely boot-warmed templates/layouts fail-closed.
6. **Prove safety with automated tests & mutation kills.** Every safety claim must be backed by automated Gradle TestKit tests on real sample Java/Spring Boot/Grails apps AND a mutation-testing proof suite verifying that:
   - Scoped production mutants are caught red by the selected subset (`0` escaped mutants).
   - Boundary mutants (config, SQL/migrations, security, layouts, boot classes, weakened tests) escalate cleanly to `FULL`.

---

## 3. Repository Reading Order

Before writing code, read:
1. [`README.md`](README.md)
2. [`docs/MARKET-LANDSCAPE.md`](docs/MARKET-LANDSCAPE.md)
3. [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
4. [`docs/IMPLEMENTATION-PLAN.md`](docs/IMPLEMENTATION-PLAN.md)

---

## 4. Verification Bar Before Any Milestone Is Marked Done

- All unit tests pass (`./gradlew check`) with zero skipped assertions.
- Gradle TestKit functional tests pass across the target Gradle/Java matrix (including `--configuration-cache`).
- Spring Boot boot-isolation integration tests pass against a real multi-context `@SpringBootTest` fixture (covering shared context reuse, `@DirtiesContext` `BEFORE_*`/`AFTER_*`, LRU eviction, aborted `prepareTestInstance`, and background async HTTP threads).
- Grails adapter integration tests pass against a real Grails 8 fixture (covering precompiled GSPs via `views.properties`, `<g:render>`, TagLibs, `UrlMappings`, and boot-warmed vs. non-boot partials).
- Mutation-kill proof suite passes `100%` (every scoped mutant fails red under `SCOPED`; every boundary mutant escalates to `FULL`).
- No binary blobs or generated build outputs committed to Git.
