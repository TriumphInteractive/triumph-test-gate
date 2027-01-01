# Implementation Plan

Milestones of the first release. **Status:** the modules, the plugins, the fixtures, and the proof harness exist on `1.0.x`. This plan is not updated in detail: [CONTRACTS.md](CONTRACTS.md) describes what was built and wins where the two differ. A box is ticked only when its exit gate has passed in hosted CI.

Targets: Grails 8 and 9, Spring Boot 4.1 and 4.2, Gradle 9, Java 21 and 25, on Linux and Windows.

## Milestone 0: Repository

- [ ] Multi-module Gradle build, version catalog, license, repository checks, workflows, documentation site

**Exit gate:** `./gradlew check --configuration-cache` passes on the skeleton.

## Milestone 1: Core

- [ ] Canonical JSON and SHA-256 digests, equal on Linux and Windows
- [ ] Bytecode graph: typed references, `dispatch` and `name` edges, shape and body digests, test detection. No join of Groovy call names with members
- [ ] Selector over both graphs and the recording, with a reason for every selected test and every escalation
- [ ] Policy: globs, unmapped and unanalyzable files, ignored files, canaries, `sourceReadingTests`, boot and initializer rules
- [ ] Append-only verification for Java and Groovy. Every edit of an existing test in another language, such as Kotlin, is named in the warning. An edit that is no pure addition escalates only with `enforceAppendOnlyTestEdits = true`
- [ ] Baselines, content-bound receipts, seal and HMAC, kill-switch, shadow check
- [ ] Engine command line

**Exit gate:** tests with compiled classes and real Git repositories cover deletions, renames, inlined constants, nested classes and closures, append-only and other test edits, corruption, and equal digests across systems.

## Milestone 2: Recorder

- [ ] Agent that records method entries, with a relocated ASM and no other dependency
- [ ] Segments by array swap, credit for late writes, hits between tests for both neighbors
- [ ] JUnit Platform listener for Jupiter and Spock
- [ ] Shards and the merger

JaCoCo is not used: it misses methods that an exception leaves before their first probe, and its reset can lose hits of other threads.

**Exit gate:** tests prove the attribution, including methods left by an exception and hits of concurrent threads; parallel test classes in one JVM and missing shards are rejected; the agent coexists with the `jacoco` plugin.

## Milestone 3: Spring Boot Adapter

- [ ] Boot windows observed by the agent around Spring's own context loads and restarts
- [ ] `@DirtiesContext`, eviction, paused contexts, failed startup, constructor injection, custom listeners
- [ ] Thymeleaf, FreeMarker, and route graph with `route:controller-views/<controller>`
- [ ] Default rules
- [ ] Fixture `spring-boot-app` with several contexts, a small context cache, an async controller, templates, and startup code

**Exit gate:** on Spring Boot 4.1 and 4.2, the boot set holds exactly the methods that ran at startup, and tests that share a context add nothing to it.

## Milestone 4: Grails Adapter

- [ ] GSP mapping, templates, layouts, tag libraries, URL mappings
- [ ] Default rules
- [ ] Fixture `grails-app`

**Exit gate:** on Grails 8 and 9, a changed partial selects only the tests of its views; a changed layout escalates; a view that ran at boot runs all tests of the test tasks that ran it at startup; a changed tag library selects the tests of every GSP that uses it.

## Milestone 5: Gradle Plugins

- [ ] The three plugins, the `testGate` DSL, and the tasks
- [ ] Isolated configurations, with a test that production archives stay identical
- [ ] Rejection of `--tests` and of excluded tasks while the gate or a recording is active
- [ ] Execution markers and reconciliation of the reports
- [ ] Configuration cache in every mode

**Exit gate:** TestKit tests pass on all fixture applications, on Linux and Windows, with Java 21 and 25.

## Milestone 6: Proof

- [ ] `:test-gate-fixtures:proveMutations -Plane=grails8|grails9 -Papp=spring-boot-app|spring-boot-projects|grails-app|grails-projects`
  - Scoped mutants in at least 8 categories: service, controller, template, tag library, helper, constant, deleted method, async endpoint. The decision is `SCOPED`, and the selected tests fail
  - Boundary mutants in at least 8 categories: application configuration, migration, security, layout, boot method (when every test task is affected), build script, static initializer, unknown file. The decision is `FULL`
  - Edited and deleted tests stay `SCOPED` by default (unless another rule escalates, such as removing a suite or suite member): the affected tests run, and the gate warns about the edit
  - Shadow drill: a deliberately missing edge trips the kill-switch and forces full runs until it is cleared
- [ ] Results and measurements with commit, machine, and command: recording cost against `forkEvery = 1`, selected share, size of the boot set

**Exit gate:** no scoped mutant escapes and every boundary mutant escalates, in all eight combinations of two lanes and four applications.

## Milestone 7: Release 1.0.0

- [ ] User documentation matches the behavior; every claim has a test
- [ ] [COMPATIBILITY.md](../COMPATIBILITY.md) lists the verified combinations
- [ ] Clean-room audit: no private names, hosts, code, or dependencies
- [ ] Accounts, environments, and secrets, then the steps of [RELEASING.md](../RELEASING.md)

## Potential 1.1.0 Candidates (Not Guaranteed)

Deferred beyond 1.0.0 until real-world CI usage justifies the added complexity and review surface:

- **Named project groups (multi-project CI ergonomics):** optional aggregate layer grouping subprojects into named CI buckets with group-scoped baselines, receipts, cross-group file isolation, and combined summaries (for large 10+ to 100+ subproject builds).
- **Graph reuse when bytecode has not changed:** avoid rebuilding `graph.json` from scratch when no compiled class or resource changed.
- **Narrower `<clinit>` / static initializer handling:** investigate whether safe static-initializer changes can be narrowed without risking missed tests across shared JVMs.
- **Explicit non-goal:** tracing coverage inside Gradle TestKit daemons or spawned child JVMs. Keep existing fail-closed `ProcessStarters` detection, separate `Test` tasks, and `policy.canaries` instead.
