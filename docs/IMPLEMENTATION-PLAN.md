# Implementation Plan — Triumph Test Gate

This is a phased, test-first implementation plan for building **Triumph Test Gate** (`com.triumphinteractive.testgate`) from an empty repository to a proven, publishable open-source Gradle plugin suite.

---

## Milestone 0 — Repository Bootstrap & Build Hygiene
**Goal:** Multi-module Gradle 9+ build, version catalog, publishing metadata, CI workflow, and clean-room OSS scaffolding.

- [ ] Initialize Git repo, Apache-2.0 `LICENSE`, `.gitignore`, `.editorconfig`.
- [ ] Configure `settings.gradle` with modules:
  - `:test-gate-core`
  - `:test-gate-runtime`
  - `:test-gate-spring-boot`
  - `:test-gate-grails`
  - `:test-gate-gradle-plugin`
  - `:test-gate-fixtures` (included builds or TestKit fixture templates)
- [ ] Pin dependencies in `gradle/libs.versions.toml` (Java 21 toolchain, ASM, JaCoCo runtime/core, JavaParser, Groovy AST, Jackson/minimal canonical JSON, JUnit 5, Spock 2.4+, Gradle Plugin Publish plugin).
- [ ] Configure `com.triumphinteractive.testgate` Maven coordinates and `com.triumphinteractive.test-gate*` plugin IDs.
- [ ] Set up GitHub Actions CI matrix: Linux + Windows, Java 21 + Java 25, Gradle 9.x, `--configuration-cache` enabled.
- **Exit Gate:** `./gradlew check --configuration-cache` passes on empty skeleton modules.

---

## Milestone 1 — Core Static Graph, Policy Engine & AST Test Verifier (`:test-gate-core`)
**Goal:** Pure JVM library with zero Gradle runtime coupling, exhaustively unit-tested.

- [ ] Implement canonical JSON serializer + deterministic SHA-256 hashing (`CanonicalJson`, `Digests`).
- [ ] Implement `BytecodeGraphScanner` using ASM `ClassRemapper`:
  - Class/method/field/annotation/signature/lambda/inner-class/closure edges.
  - Source-file-to-class mapping.
  - Compile-time constant (`public static final` primitive/`String`) detection.
  - Explicitly verify **zero** untyped Groovy `calls × members` edges.
- [ ] Implement `ImpactSelector`:
  - Base graph ∪ head graph ∪ dynamic coverage reverse-closure traversal.
  - Structured selection explanations (`why` trace for every selected test and every `FULL` escalation).
  - Policy engine (`alwaysFullRun` glob matcher, unknown-file fail-closed escalation, `bootSet` escalation, canary union).
- [ ] Implement `TestAstVerifier`:
  - Java AST append-only verifier (JavaParser).
  - Groovy/Spock AST append-only verifier (Groovy compiler parse phase; verify strings containing `"only"` / `"ignore"` do NOT false-trigger!).
  - Fail-closed fallback for unsupported languages.
- [ ] Implement `SealedReceipt` & `KillSwitch` models + verification/tamper detection.
- **Exit Gate:** 100% unit test pass covering deletions, renames, constant folding, inner/closure classes, AST append-only vs. mutation cases, tamper detection, and deterministic cross-OS hashing.

---

## Milestone 2 — Per-Test JaCoCo Recorder & Dual-Neighbor Attribution (`:test-gate-runtime`)
**Goal:** Lightweight, production-isolated test JVM recorder for JUnit 5 and Spock 2.4+.

- [ ] Implement `JacocoRuntimeBridge` using `RT.getAgent().getExecutionData(true)` with zero probe loss and thread-safe lifecycle gating.
- [ ] Implement `TestCoverageRecorder` state machine:
  - `IDLE` / `BOOT_WINDOW` / `TEST_WINDOW` / `CLEANUP_WINDOW` transitions.
  - Dual-neighbor attribution for probes firing in gaps between Test A and Test B (prevents dropped async probes and prevents `bootSet` contamination).
  - Per-worker shard writer (`worker-<pid>-<seq>.json`) and deterministic shard merger (`CoverageMerger`).
- [ ] Implement JUnit Platform `TestExecutionListener` (auto-discoverable only when enabled via system property set by Gradle plugin).
- [ ] Implement Spock `IGlobalExtension` for spec/feature/iteration/cleanupSpec lifecycle precision.
- **Exit Gate:** Unit & in-process integration tests verify exact per-test probe attribution, background-thread gap attribution, shard merging, and zero overhead when recording property is absent.

---

## Milestone 3 — Spring Boot Shared-Context Boot Isolation & Adapter (`:test-gate-spring-boot`)
**Goal:** Solve the #1 hard problem in JVM TIA without `forkEvery = 1`.

- [ ] Implement `ContextCacheMirror`:
  - Mirrors Spring Framework 6 & 7 `MergedContextConfiguration` keys (config classes, profiles, `@TestPropertySource`, `@Qualifier`, initializers, customizers, `@DynamicPropertySource`, web config, parent context).
  - Mirrors bounded LRU cache (`maxSize`, default `32`), refreshing recency strictly at iteration entry.
- [ ] Implement `SpringBootIsolationListener` (Spring `TestExecutionListener` + Spock/JUnit bridge):
  - Cache MISS -> route context boot probes into `bootSet` before test setup/body.
  - Cache HIT -> keep shared-context specs #2..#N completely out of `bootSet`.
  - `@DirtiesContext` (`BEFORE_CLASS`, `BEFORE_EACH_TEST_METHOD`, `AFTER_EACH_TEST_METHOD`, `AFTER_CLASS`) -> route reboots to `bootSet`, keep `cleanupSpec` / `@AfterAll` isolated in spec segment.
  - Aborted `prepareTestInstance()` -> flush probes to `bootSet` and mark mirror `UNCERTAIN` fail-closed.
- [ ] Implement Spring Boot `GraphContributor`:
  - `@RequestMapping` / HTTP route edges.
  - Thymeleaf (`th:replace`/`th:insert`/`th:include`) and Freemarker (`<#include>`/`<#import>`) template graphs using virtual `route:controller-views/<controller>` indirection.
- [ ] Implement Spring Boot `PolicyRuleContributor` (`application*.yml`, `META-INF/spring/**`, Liquibase/Flyway migrations, etc.).
- [ ] Build `test-gate-fixtures/spring-boot-app` (real Spring Boot app with shared contexts, `@DirtiesContext` specs, LRU eviction test with `maxSize=2`, async controller endpoint, Thymeleaf templates, and a startup warmer).
- **Exit Gate:** Boot-isolation test suite proves `0` leaked non-boot classes in `bootSet`, exact capture of startup-warmer classes in `bootSet`, accurate `@DirtiesContext` + LRU reboot routing, and clean shared-context execution speed.

---

## Milestone 4 — Grails 8+ Adapter (`:test-gate-grails`)
**Goal:** First-class Grails 8+ view, TagLib, and URL mapping impact selection on top of the Spring Boot adapter.

- [ ] Implement `GrailsGraphContributor`:
  - `views.properties` parser mapping `grails-app/views/**/*.gsp` -> compiled `gsp_*` classes.
  - GSP template/layout parser (`<g:render>`, `<g:applyLayout>`, `<meta name="layout">`, `<tmpl:>`).
  - TagLib scanner (`static namespace`, tag closures -> GSP usages).
  - `*UrlMappings.groovy` route contributor.
  - Virtual `route:controller-views/<controller>` indirection so leaf partial edits never trip controller `<clinit>` into `bootSet`, while boot-warmed templates/layouts remain in `bootSet` and escalate to `FULL`.
- [ ] Implement `GrailsPolicyRuleContributor` (`grails-app/conf/**`, `grails-app/init/**`, `grails-app/views/layouts/**`, `grails-app/migrations/**`).
- [ ] Build `test-gate-fixtures/grails-app` (real Grails 8 + Spock app with controllers, services, GSP partials, layouts, TagLibs, UrlMappings, and a startup page-shell warmer).
- **Exit Gate:** Changing a leaf GSP partial selects only the affected controller/view/integration specs (does NOT escalate to `FULL`); changing a layout or boot-warmed template escalates cleanly to `FULL`; changing a TagLib selects every affected GSP's tests.

---

## Milestone 5 — Gradle Plugin Suite, Inventory Reconciliation & Shadow Mode (`:test-gate-gradle-plugin`)
**Goal:** Idiomatic, configuration-cache-clean Gradle 9+ plugins wiring everything together.

- [ ] Implement `com.triumphinteractive.test-gate` core plugin + `testGate { ... }` extension DSL (Groovy & Kotlin DSL friendly).
- [ ] Implement `com.triumphinteractive.test-gate.spring-boot` and `com.triumphinteractive.test-gate.grails` adapter plugins.
- [ ] Implement tasks: `testGateGraph`, `testGatePlan`, `testGateVerify`, `testGateMergeCoverage`, `testGateExplain`, `testGateClearKillSwitch`.
- [ ] Wire isolated `testGateTools` / `testGateRuntime` configurations; assert production jar/war classpath invariance in TestKit.
- [ ] Implement JUnit XML execution inventory reconciliation (fail closed if any selected spec failed to run or was silently filtered/skipped).
- [ ] Implement shadow-mode check on `FULL` runs + automatic `killswitch.json` tripping and recovery.
- [ ] Verify full Gradle Configuration Cache compatibility (`--configuration-cache`) across all tasks and modes (`preflight`, `shadow`, `authoritative`).
- **Exit Gate:** End-to-end Gradle TestKit suites pass on all 3 fixture apps (`java-library-app`, `spring-boot-app`, `grails-app`) on Linux and Windows, Java 21 and Java 25.

---

## Milestone 6 — Public Proof Harness (Mutation-Kill & Replay Benchmark)
**Goal:** Hard empirical proof ready to publish in the OSS README.

- [ ] Build an automated **Mutation-Kill Proof Suite** (`:test-gate-fixtures:proveMutations`) running against both `spring-boot-app` and `grails-app`:
  - **Scoped mutants (≥ 8 distinct categories):** service business logic bug, controller bug, leaf Thymeleaf/GSP template bug, TagLib bug, helper utility bug, constant change, deleted method, async endpoint bug -> verify `decision == SCOPED`, `selectedCount << totalCount`, and the selected subset **kills every mutant RED** (`0` escapes).
  - **Boundary mutants (≥ 8 distinct categories):** `application.yml` change, DB migration change, security config change, shared layout change, startup-warmer/boot-set class change, build script change, weakened existing test assertion, unmapped unknown file -> verify `decision == FULL` on every single one.
  - **Shadow kill-switch drill:** Inject a deliberate missing-edge defect on a `FULL` run -> verify `killswitch.json` trips automatically and forces the next scoped edit to `FULL` until cleared.
- [ ] Publish reproducible benchmark numbers (recording overhead vs. `forkEvery = 1`, selection ratio on real diffs, `bootSet` size, and `100%` mutation-kill score) in `README.md`.

---

## Milestone 7 — Open-Source Release Polish & Publishing
**Goal:** Ready for public GitHub release and Gradle Plugin Portal (`0.1.0`).

- [ ] Write concise user guides:
  - Quickstart (Java/Kotlin, Spring Boot, Grails)
  - Setting up CI baseline archiving & sealed receipts
  - Tuning `alwaysFullRun`, `canaries`, and `sourceReadingTests`
  - Diagnosing escalations with `testGateExplain` and handling `killswitch.json`
- [ ] Verify Gradle Plugin Portal metadata, POM metadata, signing, and reproducible builds.
- [ ] Final clean-room audit: grep entire repo to verify zero private/proprietary strings, hostnames, or dependencies.
- [ ] Tag `v0.1.0` and publish to Gradle Plugin Portal / Maven Central.
