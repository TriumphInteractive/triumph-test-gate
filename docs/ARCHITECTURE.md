# Architecture & Technical Specification

This document defines the modular architecture, data models, algorithms, safety invariants, and subtle edge cases that **Triumph Test Gate** (`com.triumphinteractive.testgate`) must implement.

---

## 1. Modular Project Layout

```text
triumph-test-gate/
├── settings.gradle
├── build.gradle
├── gradle/
│   └── libs.versions.toml
├── test-gate-core/                 # Pure JVM engine: ASM bytecode graph, diff engine,
│                                   # reverse closure, policy engine, AST verifier,
│                                   # canonical JSON, SHA-256 sealing, shadow kill-switch
├── test-gate-runtime/              # Lightweight test-JVM runtime (NO Gradle dependency):
│                                   # JaCoCo RT bridge, per-test probe recorder,
│                                   # JUnit 5 TestExecutionListener, Spock GlobalExtension,
│                                   # between-test dual-neighbor attribution
├── test-gate-spring-boot/          # Spring Boot adapter (Spring Framework 6 & 7):
│                                   # ContextCacheMirror, @DirtiesContext & LRU handling,
│                                   # @RequestMapping/RouterFunction & Thymeleaf/Freemarker
│                                   # template graph contributors, Spring config escalation rules
├── test-gate-grails/               # Grails 8+ adapter (builds on spring-boot adapter):
│                                   # views.properties GSP mapper, <g:render>/layout/TagLib
│                                   # graph contributor, UrlMappings routes, virtual
│                                   # route:controller-views/<ctl> indirection
├── test-gate-gradle-plugin/        # Gradle 9+ plugins & tasks:
│                                   # com.triumphinteractive.test-gate
│                                   # com.triumphinteractive.test-gate.spring-boot
│                                   # com.triumphinteractive.test-gate.grails
└── test-gate-fixtures/             # Self-contained verification fixtures (TestKit + Proof):
    ├── java-library-app/           # Plain Java 21 + JUnit 5 fixture
    ├── spring-boot-app/            # Multi-context @SpringBootTest + Thymeleaf + @DirtiesContext + async controller fixture
    └── grails-app/                 # Grails 8 + Spock + GSP + TagLib + UrlMappings + startup warmer fixture
```

### Classpath Isolation Invariant
- `test-gate-runtime`, `test-gate-spring-boot` runtime hooks, and JaCoCo agent jars are wired **exclusively** through dedicated Gradle configurations (`testGateTools`, `testGateRuntime`) attached to `Test` tasks when collection is enabled (`-PtestGateCollect=true` or task config).
- Production configurations (`compileClasspath`, `runtimeClasspath`, `bootJar`, `war`) must remain **byte-for-byte identical** whether Triumph Test Gate is applied or not.

---

## 2. Plugin SPI (How Adapters Plug Into Core)

Core defines clean SPI interfaces loaded via Gradle plugin registration (or `ServiceLoader` for CLI/worker helpers):

1. **`GraphContributor`** — Adds static nodes and directed edges `(sourceNode -> targetNode, edgeKind)` to the project dependency graph (e.g., bytecode class references, Thymeleaf templates, GSP views, TagLibs, URL routes, optional JS/CSS asset edges).
2. **`BootIsolationStrategy`** — Hooks into the test JVM lifecycle (`test-gate-runtime`) to distinguish shared framework bootstrap probes (`bootSet`) from per-test execution probes (default no-op for plain JVM; `SpringContextBootIsolationStrategy` for Spring Boot & Grails).
3. **`PolicyRuleContributor`** — Contributes default framework-level escalation paths/patterns (e.g., `application*.yml`, `logback*.xml`, `UrlMappings.groovy`, layouts, `db/migration/**`, `migrations/**`), always inspectable and overridable via the user's `testGate.policy` DSL.
4. **`TestAstVerifier`** — Language-specific AST checker for append-only test verification (Java via JavaParser, Groovy/Spock via Groovy compiler AST, Kotlin via Kotlin compiler/PSI or fail-closed fallback if Kotlin verifier isn't enabled).

---

## 3. Static Dependency Graph Engine (`test-gate-core`)

### 3.1 Node Taxonomy
Every node has a typed, canonical ID:
- `class:<internal/ClassName>` (e.g. `class:com/example/OrderService`)
- `file:<repo/relative/path>` (normalized forward slashes, e.g. `file:src/main/resources/templates/order.html`)
- `test:<fqcn>` (e.g. `test:com.example.OrderServiceSpec`)
- `route:<framework-route-id>` (virtual indirection node, e.g. `route:controller-views/order`, `route:http:/orders`)
- `resource:<classpath/path>` (e.g. `resource:messages.properties`)

### 3.2 ASM Bytecode Scanning (`BytecodeGraphScanner`)
- Uses ASM `ClassReader` + `ClassRemapper` / `Remapper` to extract **all** referenced class types from compiled `.class` files:
  - superclass, interfaces, annotations (class/method/field/parameter/type), generic signatures
  - field descriptors, method descriptors, `invoke*` owners/descriptors, `ldc` class literals, `invokedynamic` bootstrap methods & handles, `try/catch` exception types, inner/outer/nest-host classes
- Maps every `.class` back to its owning source file (via `SourceFile` attribute + source-set directory resolution) so a Git diff of source files maps deterministically to all inner classes, closures (`Foo$_bar_closure1`), and synthetic classes generated from that source file.
- **CRITICAL LESSON (Groovy / Dynamic Languages):**
  - **NEVER** create synthetic edges by joining untyped Groovy dynamic call-site method names against every class defining a method with the same name (`calls × members`). On medium/large Groovy codebases, common names (`get`, `save`, `render`, `find`, `execute`) explode graph density 5×–10× and collapse selection precision to near-100%.
  - Instead, rely on: (a) ASM `ClassRemapper` typed references, (b) dynamic per-test JaCoCo coverage (which captures actual runtime Groovy/MOP/reflection dispatch accurately!), and (c) explicit framework `GraphContributor` edges for views, routes, and tag libraries.

### 3.3 Base + Head Compiled Graph Union
- Selection compares the **base** graph (from `baseRef` or archived baseline) **and** the **head** graph (from the current compiled workspace):
  - Captures **deletions and renames** (a deleted method/class referenced by a test in `base` still selects that test even though `head` no longer has the edge).
  - Captures **newly introduced edges** in `head`.
- Handles **Java/Kotlin/Groovy compile-time constant inlining**: if a changed source file defines a `public static final` primitive/`String` constant (detected via ASM field inspection), conservatively mark all static importers/referencing classes—or escalate if the constant is referenced across >N classes / in a `bootSet` class.

### 3.4 Source-Reading Tests (Meta-Tests / Architecture Tests)
- Many codebases have architecture/lint tests (e.g., ArchUnit, custom file-scanning specs) that read source/template/config files from disk via `Files.walk`, `new File("src/...")`, or `ClassPathScanningCandidateComponentProvider`.
- Provide a first-class DSL & heuristic hook (`sourceReadingTests` / `pathWatchers`) so tests that scan directories/globs are explicitly linked to matching `file:` nodes in the static graph (and never missed because they don't import the scanned classes).

---

## 4. Dynamic Per-Test Coverage Engine (`test-gate-runtime`)

### 4.1 Recording Architecture
- Attaches the JaCoCo Java agent (`output=none`, `jmx=false`, `inclnolocationclasses=false`, configurable `includes` matching project packages) to test JVMs only when recording is active.
- Uses `org.jacoco.agent.rt.RT.getAgent().getExecutionData(true)` (atomic read-and-reset) at precise test lifecycle boundaries.
- Emits per-worker NDJSON/JSON shard files (`build/test-gate/coverage/worker-<pid>-<seq>.json`) containing:
  - `schemaVersion`
  - `bootClasses`: sorted set of class names whose probes fired during bootstrap/isolated-boot windows
  - `testCoverage`: map of `test:<fqcn>` -> sorted set of touched `class:<internalName>`
  - `ambiguousBetweenTests`: audit metadata for dual-neighbor attributions
  - `workerStats`: test count, context boots, evictions, dirtied reboots, duration
- A Gradle merge task combines all worker shards deterministically into canonical `coverage.json` (sorted keys/values) and checks that every executed test class in JUnit XML reports is accounted for.

### 4.2 Between-Test Async & Background Attribution
In real web/integration suites (embedded Tomcat/Jetty/Netty, HTMX/AJAX calls, scheduled/async threads), background threads from Test A can still be executing bytecode *after* Test A finishes and *before* Test B starts.
- **Invariant:** Probes collected in the gap between Test A's teardown and Test B's setup must **never be silently dropped** and must **never pollute `bootSet`** (unless a context boot/reboot actually occurred!).
- **Dual-Neighbor Attribution:** Attribute idle-gap probes conservatively to **both** the immediately preceding test (Test A) and the immediately following test (Test B) (or to `bootSet` if no preceding test existed yet in that worker JVM). This is sound (over-approximates slightly at worst, never under-selects) and keeps `bootSet` clean.

---

## 5. Spring Boot Shared-Context Boot Isolation (`test-gate-spring-boot`)

This is the core technical differentiator of **Triumph Test Gate**.

### 5.1 The Problem
In a `@SpringBootTest` suite, Test #1 in a worker JVM pays the cost of booting the Spring `ApplicationContext` (loading hundreds/thousands of beans, auto-configurations, entity managers, startup warmers). Tests #2..#N reuse that cached context.
- **Naive JaCoCo per-test recording fails catastrophically:** Test #1 gets credited with 1,500+ boot classes, while Tests #2..#N don't show the boot classes at all—or worse, every test looks like it depends on every bean in the context.
- **Yoriwake's workaround (`forkEvery = 1`)** destroys shared-context performance (~4× slower recording).
- **SAP Smart Test Picker** explicitly disclaims shared cached web contexts.

### 5.2 The Solution: `ContextCacheMirror` + Lifecycle State Machine
Implement a JUnit 5 `TestExecutionListener` / Spock `IGlobalExtension` + Spring `TestExecutionListener` (registered with highest precedence around `DependencyInjectionTestExecutionListener` and `DirtiesContext*TestExecutionListener`) that tracks an exact in-JVM mirror of Spring's `DefaultContextCache`:

1. **Exact Context Key Mirroring:**
   Mirror the full `MergedContextConfiguration` identity:
   - config/context classes, component locations, active profiles, property source locations & inlined properties (`@TestPropertySource`, including empty/default annotations), `ApplicationContextInitializer` classes, `ContextCustomizer`s (e.g., `@MockitoBean`/`@MockBean`, `@DynamicPropertySource`, Testcontainers), `@WebAppConfiguration`, `ContextLoader` class, and parent context.
   - Mirror Spring's default bounded LRU cache (`spring.test.context.cache.maxSize`, default `32`).
   - **Rule:** Refresh LRU recency **only** at test/iteration entry (`enterIteration`), matching Spring's actual cache access order.

2. **Separating Boot Probes from Test Probes:**
   - Before entering a test class/iteration, check `ContextCacheMirror`:
     - **Cache MISS (or pending `@DirtiesContext` reboot):** Flush pre-boot probes (dual-neighbor attribution), enter `BOOT_WINDOW`, allow Spring's `prepareTestInstance()` / `beforeTestClass()` to initialize/reboot the context, then flush probes directly into **`bootSet`** before the test's own `setup` / `@BeforeEach` / test body executes!
     - **Cache HIT:** Context is already warm. Do **not** route probes into `bootSet`; enter `TEST_WINDOW` cleanly for the test's own `setup` / body / `cleanup`.

3. **Every Subtle Edge Case We Must Handle (Learned the Hard Way):**
   - **`@DirtiesContext` (`BEFORE_CLASS`, `BEFORE_EACH_TEST_METHOD`, `AFTER_EACH_TEST_METHOD`, `AFTER_CLASS`):**
     - `BEFORE_*` triggers a reboot *before* the test body -> probes during that reboot belong in `bootSet`, NOT the test.
     - `AFTER_EACH_TEST_METHOD` marks the context dirty *after* an iteration -> the *next* iteration's `prepareTestInstance()` will trigger a reboot -> route that pending reboot window to `bootSet`, **while keeping `cleanupSpec()` / `@AfterAll` isolated in the spec's own segment** (never leaking teardown code into `bootSet`!).
   - **LRU Cache Eviction:** When the 33rd distinct `MergedContextConfiguration` enters the cache, Spring evicts the least-recently-used context. `ContextCacheMirror` mirrors that eviction so if a later test returns to the evicted key, it correctly predicts a cache MISS and routes the reboot probes to `bootSet`.
   - **Aborted `prepareTestInstance()` / Failed Context Startup:** If Spring throws mid-preparation (leaving LRU state uncertain), immediately flush probes to `bootSet` and mark `ContextCacheMirror` state as `UNCERTAIN` (fail-closed: conservatively treat the next boot check as a possible boot until re-synchronized).
   - **Shared-Context Specs #2..#N:** Ensure `bootSet` is strictly populated during actual context boot/reboot windows—so shared-context specs #2..#N never leak view fragments, controllers, or services into `bootSet`.

### 5.3 Spring Boot Static Graph Contributors
- **Web Routes:** Map `@Controller` / `@RestController` / `@RequestMapping` / `@GetMapping` / `@PostMapping` / `RouterFunction` annotations to `route:http:<method>:<path>` nodes.
- **View Templates (Thymeleaf / Freemarker / Mustache):**
  - Scan controller return strings / `ModelAndView` literals + `th:replace` / `th:insert` / `th:include` / `<#include>` / `<#import>` directives.
  - Link templates to controllers via virtual `route:controller-views/<controller>` nodes (see §6.2 below for why this indirection is essential!).
- **Default Spring Boot Policy Escalations:** `application*.yml`, `application*.properties`, `bootstrap*.yml`, `META-INF/spring/**`, `db/migration/**`, `db/changelog/**`, `@Configuration` / `@AutoConfiguration` classes touched in `bootSet`.

---

## 6. Grails 8+ Adapter (`test-gate-grails`)

Builds directly on `test-gate-spring-boot` (inheriting `ContextCacheMirror` + Spock support) and adds a compact, high-value Grails graph contributor:

### 6.1 Grails Graph Edges
1. **Precompiled GSPs (`views.properties`):** Parse Grails' compiled `views.properties` manifest to map every `grails-app/views/**/*.gsp` file to its exact compiled `gsp_*` class name (`class:gsp_...`). This bridges static `.gsp` file edits directly into JaCoCo dynamic coverage!
2. **GSP Template & Layout Graph:** Parse `<g:render template="..." .../>`, `<g:applyLayout name="..."/>`, `<meta name="layout" content="..."/>`, and `<tmpl:.../>` tags to build directed edges between views, partials, and layouts.
3. **TagLibs:** Map `*TagLib.groovy` `static namespace = "..."` and closure tag names (`<ns:tag .../>`) to all GSPs invoking that tag, and link TagLib classes to their source files.
4. **URL Mappings:** Parse `*UrlMappings.groovy` to link URL patterns/controller/action/view mappings to controllers and views.

### 6.2 CRITICAL LESSON — Virtual Controller-View Route Indirection
- **The Trap:** If a leaf view partial (`_row.gsp`) has a direct edge `file:_row.gsp -> class:SomeController`, and `SomeController` is registered as a Spring bean (so `SomeController.<clinit>` ran during context boot and sits in `bootSet`), then reverse-closure sees `file:_row.gsp -> class:SomeController ∈ bootSet` and **falsely escalates every leaf view edit to a FULL run!**
- **The Fix:** Route controller-rendered views through a virtual node `route:controller-views/<controllerName>`:
  - `file:grails-app/views/orders/_row.gsp -> file:grails-app/views/orders/show.gsp -> route:controller-views/orders`
  - Tests exercising `/orders/**` or `OrdersController` (via controller tests, integration tests, or dynamic coverage of the compiled `gsp_orders_*` class) connect to `route:controller-views/orders` or `class:gsp_orders_*`, **without** walking backwards into `OrdersController`'s Spring bean `<clinit>` in `bootSet`!
  - Meanwhile, genuinely boot-warmed templates (e.g., layouts or startup-prewarmed shells whose compiled `gsp_*` class actually executed inside a `BOOT_WINDOW`) ARE directly in `bootSet` and still **fail closed to FULL**!

---

## 7. Fail-Closed Policy, AST Test Verification & Release-Gate Semantics

### 7.1 Selection Algorithm (`SCOPED` vs. `FULL`)
Given `baseRef..HEAD` (or working tree diff):
1. Check `killswitch.json` -> if tripped, force **`FULL`** with explicit reason (`KILLSWITCH_ACTIVE`).
2. Verify baseline `coverage.json` + `receipt.json` seal (if `requireSealed = true`) -> if missing, corrupted, mismatched schema/toolchain, or unsigned/invalid digest, force **`FULL`**.
3. Classify every changed/added/deleted/renamed file:
   - Matches `alwaysFullRun.paths` -> force **`FULL`**.
   - Unknown/unmapped file type outside ignored docs/README globs -> force **`FULL`**.
   - Existing test file modified in a non-append-only way (AST verifier fails) -> force **`FULL`**.
4. Map changed files to affected nodes across `staticGraph(base) ∪ staticGraph(head)`.
5. Check if any affected node intersects `bootSet` (when `escalateOnBootSetTouch = true`) -> if yes, force **`FULL`**.
6. Compute reverse transitive closure across `staticGraph(base) ∪ staticGraph(head) ∪ dynamicCoverage(baseline)`.
7. Union with:
   - All directly changed/added test files.
   - All configured `canaries`.
8. Emit canonical `selection.json` with:
   - `decision`: `SCOPED` | `FULL`
   - `reasons`: structured machine-readable explanation for every escalation or selected test (why each test was chosen!)
   - `selectedTests`: sorted list by test task (`test`, `integrationTest`, etc.)
   - `selectionSha256`

### 7.2 AST Append-Only Test Verification
Prevents a subtle release-gate loophole where someone weakens or deletes an existing assertion in a test file (or adds `@Disabled` / `@Ignore` / `@PendingFeature` / `.only`) and only runs a scoped subset:
- Compares base vs. head AST of every modified test file:
  - **Allowed for `SCOPED`:** Adding new test methods/features, adding new `where:` data rows, or adding harmless comments/whitespace/imports needed by newly added test methods.
  - **Escalates to `FULL`:** Modifying or deleting any existing test method body, `setup`/`cleanup` fixtures, shared helper methods, annotations (`@Ignore`, `@Disabled`, `@PendingFeature`, `@Requires`, `@Tag`), or class-level annotations.
- **Implementation:**
  - Java: JavaParser AST normalization & structural diff.
  - Groovy/Spock: Groovy compiler AST (`CompilationUnit` / `AstBuilder` / `SourceUnit` parse phase) structural diff — explicitly avoids regex traps (like matching the English word `"only"` inside a Spock test title string!).
  - Unrecognized test language -> fail-closed escalate to `FULL`.

### 7.3 Exact Execution Inventory Reconciliation & Sealed Receipts
For `mode = 'authoritative'`:
1. After selected test tasks finish, parse JUnit XML reports and verify:
   - **100% of `selectedTests` actually executed** (zero missing specs, zero silent Gradle filter mismatches, zero unexpected skips).
   - **Zero test failures or errors.**
2. Emit canonical `receipt.json` containing:
   - `schemaVersion`, `commitSha`, `baseRef`, `mode`, `decision`
   - `toolchainFingerprint` (Java version/vendor, Gradle version, OS/arch, optional custom hooks)
   - `baselineCoverageSha256`, `baseGraphSha256`, `headGraphSha256`, `selectionSha256`
   - `executedInventory`: exact test counts and spec list verified against JUnit XML
   - `sealSha256`: deterministic SHA-256 over the canonical receipt payload (and optional HMAC/signing hook for CI environments).

### 7.4 Shadow Mode & Durable Kill-Switch
- On every **`FULL`** run (e.g., nightly, release branch, or escalated PR):
  - Also run the selector in `shadow` mode against the diff to compute `wouldHaveSelected`.
  - If any test **outside** `wouldHaveSelected` fails during the full run (and is not excluded as a known infra error), write a durable `killswitch.json` recording the escaped test, changed files, commit SHA, and timestamp.
  - While `killswitch.json` exists and is unacknowledged, all subsequent authoritative runs automatically force **`FULL`** until the root cause (missing edge, missing policy rule, or dynamic indirection) is fixed and the kill-switch is explicitly cleared.

---

## 8. Gradle Tasks & User Experience

| Task | Purpose |
|---|---|
| `testGateGraph` | Compiles/scans bytecode + framework adapters and writes canonical `build/test-gate/graph.json`. |
| `testGatePlan` | Evaluates Git diff + base/head graphs + sealed baseline + policy + AST verifier; writes `selection.json` and prints a concise human-readable summary (`SCOPED: 42/850 specs (4.9%)` or `FULL: touched bootSet class FooConfig`). |
| `testGateVerify` | Runs selected tests (or full suite if escalated), reconciles exact JUnit XML execution inventory, updates shadow kill-switch on full runs, and writes sealed `receipt.json`. |
| `testGateMergeCoverage` | Merges per-worker JaCoCo coverage shards from a `-PtestGateCollect=true` full run into canonical `coverage.json` and verifies spec completeness. |
| `testGateExplain` | Diagnostic task: `--file path/to/File.groovy` or `--test com.example.FooSpec` explains the exact shortest path in the static/dynamic graph connecting them. |
| `testGateClearKillSwitch` | Explicitly clears a tripped `killswitch.json` with a required `--reason` audit trail. |
