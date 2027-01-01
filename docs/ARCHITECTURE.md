# Architecture

This document describes the parts of Triumph Test Gate, their algorithms, and the reasons for them. [CONTRACTS.md](CONTRACTS.md) holds the exact interfaces, file formats, and rules, and wins where the two differ. This is a planning document: it explains the design, and the contracts and the [user documentation](../docs-site/modules/ROOT/pages/index.adoc) describe what was built.

## 1. Modules

```text
test-gate-core/            engine: bytecode graph, diff, selection, policy, test verification, merge, receipts, CLI
test-gate-runtime/         recorder: Java agent and JUnit Platform listener for the test JVM, boot isolation
test-gate-spring-boot/     Spring Boot adapter: view and route graph, rules
test-gate-grails/          Grails adapter on top of it: GSP, tag library, and URL mapping graph, rules
test-gate-gradle-plugin/   the three Gradle plugins, their DSL, and their tasks
test-gate-fixtures/        standalone applications and the mutation proof
docs-site/                 Antora documentation
```

### Three Class Paths

The Gradle plugin depends on no other module. It resolves them into two configurations of their own:

- `testGateTools` (core, adapters, parsers) is the class path of a separate engine process. Our Groovy parser therefore meets neither Gradle's Groovy nor the user's.
- `testGateRuntime` (only the recorder) is added to `Test` tasks only while they record. It brings no third-party library that others can see.

Production configurations and archives are identical with and without the plugin.

## 2. Extension Points

| Interface | Purpose |
| --- | --- |
| `GraphContributor` | Adds nodes and edges for files that bytecode does not show, such as views and routes |
| `PolicyRuleContributor` | Adds default escalation rules with stable ids, which a user can disable |
| `TestSourceVerifier` | Decides for one file extension whether an edit only adds tests |

The engine finds them with `ServiceLoader`.

## 3. Static Graph

### 3.1 Nodes and Edges

Nodes have typed ids: `class:com/example/OrderService`, `file:src/main/resources/templates/order.html`, `test:com.example.OrderSpec`, `route:controller-views/orders`, and `dispatch:com/example/PricingPolicy`.

`Edge(source, target)` means that the source depends on the target. Impact walks backwards from what changed.

### 3.2 Bytecode

ASM reads every type reference of the compiled classes: hierarchy, annotations, signatures, call owners, class literals, `invokedynamic` handles, and exception types. A source file maps to all classes compiled from it, including closures and nested classes.

- **Interfaces.** A caller of an interface depends on a `dispatch:` node, which depends on the implementations. A changed implementation reaches the callers of the interface, but not its sibling implementations.
- **Groovy.** Untyped calls are never joined with all members of the same name. Names such as `get` or `save` would connect everything. Typed references and the recording cover what is known; the rest is a documented limitation.
- **Names.** A string constant or annotation value that equals the name of a project class is an edge of its own kind.

### 3.3 Two Graphs and Digests

The selector uses the graph of the baseline and the graph of the current classes, so that deleted and new edges both count. It compares the digests of *all* classes, without debug information. This finds inlined constants without a source heuristic: every class that inlined a changed constant has a changed body. It also means that a change of comments or formatting affects nothing.

### 3.4 Tests That Read Files

A test that scans sources or reads a template from disk has no edge to those files. `sourceReadingTests` declares them.

## 4. Recording

### 4.1 Why an Own Agent and Not JaCoCo

The first design used the JaCoCo agent. Two of its properties contradict "fail closed":

- A method that is left by an exception from a callee before its first probe leaves no hit. `int read() { return Integer.parseInt("bad"); }` looks as if it never ran, so a test that depends on it would be skipped.
- `getExecutionData(true)` copies the live arrays and then clears them. A hit from another thread between the two steps is lost.

Selection needs neither lines nor branches, only "was this method entered". The recorder is therefore a small agent that inserts one static call at the entry of every project method, including constructors, static initializers, and synthetic methods. It adds no members, so reflection and Spring see unchanged classes, and it can run beside the `jacoco` plugin. A project class that can't be instrumented makes the recording unusable as a baseline.

### 4.2 Ownership

A JUnit Platform listener assigns hits to the top-level test class that runs, including `@BeforeAll`, `setupSpec`, and their counterparts. A small Spock extension adds the initializers of `@Shared` fields, which run before Spock reports the start of a specification. The recorder switches between test classes by swapping the hit array instead of clearing it. It reads old arrays again at the end, so that a late write is credited to the segment that it began in.

Hits between two test classes, for example from a request thread, count for both neighbors. If there is no preceding test, they count as boot. Two test classes that overlap in one JVM make the recording uncertain, and it can't become a baseline.

### 4.3 Shards and Merge

Each test JVM writes a shard. The merge fails if a shard is missing, incomplete, or uncertain, if the bytes of a recorded class differ from the compiled class, or if a test class of the JUnit XML reports is in no shard.

## 5. Spring Boot: Boot Isolation

### 5.1 The Problem

In a `@SpringBootTest` suite, the first test of a JVM starts the application context, and later tests reuse it. A plain recording credits the whole startup to the first test and nothing to the others. One JVM per test class avoids that, but gives up the shared context.

### 5.2 Boot Windows

The recorder puts the start of a context into a window of its own. It observes Spring instead of taking part in the test: the agent brackets the method through which every test gets its context (`loadContext` of the `CacheAwareContextLoaderDelegate`).

- Spring's own cache is the authority. If it does not have the context when the load begins, everything until the load ends goes to the boot set: evictions, parent contexts, startup runners, and a failed start.
- An ordinary cache hit opens no window. Spring 7 pauses unused contexts and restarts them on access, and only the pause and the restart are windows then.
- What a framework keeps of project code beyond the test class is added to the boot set and stays with the running test as well: what a context, a bean factory, or a Spring Boot application makes or learns after its start (a lazy bean, a bean of a scope that outlives the test class), the result of a `@Cacheable` method with everything that decides about its entry (conditions, keys, the veto), and choices that a framework remembers, such as which argument resolver, converter, or listener to use. One table in the recorder lists the observed methods ([contracts](CONTRACTS.md), section 6). The exception is a context that is closed before the test class ends that made it.
- A method of the project that overrides a method of a library and returns a value counts in the same way in test classes that share something, unless its contract is on a short list of contracts that a library asks every time. This is the net for libraries that the table does not know.
- Closing a context because of `@DirtiesContext` belongs to the test. The reboot is the window of the next load.
- It does not matter who asks for the context: a listener, constructor injection, a `@BeforeAll` parameter, or the test itself.

Nothing of the gate is visible to Spring: no listener, no customizer, no change of a cache key. Contexts start when they would start anyway, for example after a Testcontainers extension has started its resource. If the recorder does not find the methods that it has to observe, the recording cannot become a baseline.

### 5.3 Method-Level Boot Set

Spring creates every bean at startup. A boot set of classes would turn each edit of a service or controller into a full run. The boot set therefore stores methods, per test task. A changed class runs all tests of the test tasks that ran it at startup if a boot method changed or its shape changed and startup code can see that, and escalates to a full run if every task is affected, if component scanning can see it, or if it can only be discovered by name. The exact rules are in section 6 of the contracts.

A static initializer runs once per JVM, and all later tests depend on it without a trace. A changed initializer that ran during the recording therefore escalates too.

### 5.4 Views and Routes

The adapter reads Thymeleaf, FreeMarker, and Mustache references, controller mappings, and view names. Default rules escalate for application configuration, migrations, security code, and layouts. Section 4 of the contracts says what it reads of each template engine and which of that a test of this repository covers.

## 6. Grails

The Grails adapter builds on the Spring Boot adapter and adds:

- GSP files to their precompiled classes, from `views.properties`
- `<g:render>`, `<tmpl:...>`, `<g:applyLayout>`, and layout `<meta>` tags
- tag libraries to the GSPs that use their tags
- `UrlMappings` to controllers and views

### 6.1 Views Without Their Controller

Controllers never get an edge to their views. A controller is a bean, so an edge would drag the boot set into every view edit. Instead, views belong to a virtual node `route:controller-views/<controller>`. A test whose recording contains the controller is selected if that node is affected, without a boot check of the controller. A view that did run at boot, for example because startup code warms it, runs all tests of the test tasks that ran it at startup.

## 7. Selection and Gate

### 7.1 Decision

The diff starts at the baseline commit and ends at the working tree, untracked files included. Starting at the merge base would miss changes between the baseline and the merge base. The selector collects all reasons for a full run, and decides `FULL` if there is one. Otherwise it selects:

- tests that reach a changed node in either graph or in the recording
- changed and new tests, and tests that the baseline does not know
- canaries and matching `sourceReadingTests`
- tests that compiled another version of a project class in the recording, in every run

A consequence: a change that escalates, such as a migration, keeps escalating until there is a baseline that contains it. Refresh the baseline often.

### 7.2 Weakened Tests

A run must not hide a deleted assertion. An existing test file may gain tests, data rows, comments, and imports without a word. Every other edit is named in a warning, also a rename or deletion: in the plan, in the verification, and in the receipt. It selects the tests that it can affect. A full run would not find a weakened test either, so it is only an option (`enforceAppendOnlyTestEdits`). Java and Groovy sources are parsed for this. Other languages, including Kotlin, have no verifier, so every edit of them is named.

### 7.3 Verification and Receipts

`testGateVerify` parses the JUnit XML reports and requires that every planned test ran and passed, with the expected number of invocations per test method. It also compares the content digests of all changed files and of the graph with the plan. A marker with the id of the plan proves that each task ran for this plan, so reports of an earlier run don't count.

The receipt names the commit, the change set digest, the decision, the toolchain, the digests of the inputs, and the executed inventory. Its SHA-256 seal detects corruption and mix-ups. Only the optional HMAC protects against edits by somebody without the key. See [SECURITY.md](../SECURITY.md).

### 7.4 Shadow Mode and Kill-Switch

Every full run also computes what a selection would have chosen. If a test outside that set fails, and the selector itself would have decided `SCOPED`, it missed something: the kill-switch file is written, and every later run is `FULL` until somebody clears it with a reason. The file is outside the build directory, because `clean` must not reset it.

## 8. Tasks

| Task | Purpose |
| --- | --- |
| `testGateGraph` | Writes the dependency graph of the compiled project |
| `testGatePlan` | Writes `selection.json` and `summary.md`, and prints a summary |
| `testGateVerify` | Runs the planned tests, checks them, and writes `receipt.json` and `summary.md` |
| `testGateMergeCoverage` | Creates a baseline from a complete run with `-PtestGateCollect=true` |
| `testGateListTests` | Lists the test classes of a recording that is split over several builds |
| `testGateRecordPart` | Records one part of it, with `-PtestGateCollect=true` and `-PtestGatePart=<file>` |
| `testGateMergeParts` | Creates a baseline from all parts, and runs no test |
| `testGateStartParts` | Plans a gate run that is split over several builds, with `-PtestGateRun=<directory>` |
| `testGateRunPart` | Runs one part of it, with `-PtestGatePart=<file>` |
| `testGateVerifyParts` | Checks all parts and writes the receipt, with `-PtestGateRunId=<id>`, and runs no test |
| `testGateCheckReceipt` | Checks that the receipt of a run covers the commit that is released |
| `testGateExplain` | Explains how a file (`--file`) and a test (`--test`) are connected |
| `testGateClearKillSwitch` | Clears the kill-switch, with `--reason`, and writes the audit log |

Tests are gated only if `testGateVerify` is in the task graph. A plain test run is not affected.
