# Changelog

This project follows [Semantic Versioning](https://semver.org/). Before the final `1.0.0` release, the DSL and file formats can still change.

## Unreleased

## 1.0.0-M1 (2027-01-02)

First milestone release of Triumph Test Gate:

- Test selection from a static bytecode graph and method-entry recordings per test class. `policy.bodyChanges` chooses how far a change reaches: with `'recorded'` the recording alone decides about changed method bodies and pages, and the walk from other changes ends at the first classes and pages that ran in the recording. With `'graph'` every connection counts.
- Spring Boot adapter: method-level boot isolation with shared contexts, observed by the recorder without a Spring test listener or context customizer, and view graphs.
- Grails adapter: GSP, layout, tag library, and URL mapping graphs.
- Fail-closed policy with reason codes, sealed baselines, content-bound receipts, shadow mode, and a kill-switch.
- Warnings about edited tests: the tests that an edit of an existing test can affect run, and the plan, the verification, and the receipt warn that a person has to review it. With `policy.alwaysFullRun.enforceAppendOnlyTestEdits = true`, such an edit requires all tests.
- Concise Markdown summaries (`build/test-gate/summary.md`) written by `testGatePlan`, `testGateVerify`, and `testGateVerifyParts`, and automatically appended to `GITHUB_STEP_SUMMARY` on GitHub Actions.
- Builds with several projects: a gate also covers the projects that its test tasks use, so a change in a library selects tests like a change in the project itself. A new or changed `.java` or `.groovy` source of a project that no gated test task uses runs nothing. Deleted source files of any other project, all other files of an unused one, and build logic still run everything. The pages of a Grails plugin in the build select tests like those of the application. Two different classes with one name in these projects fail `testGateGraph`.
- Split recordings: `testGateListTests`, `testGateRecordPart`, and `testGateMergeParts` make one baseline from a recording that is divided over several builds.
- Gate runs in parts: `testGateStartParts`, `testGateRunPart`, and `testGateVerifyParts` divide the tests of one plan over several builds and give one verdict.
- A test class that compiles its own version of a project class with Groovy, as a test of an upgrade does, runs in every gate run, with the reason `COMPILES_PROJECT_CLASS`. The recording is refused if a shared context or a library can keep what such a version computed.
- Targets: Grails 8 and 9, Spring Boot 4.1 and 4.2, Gradle 9, Java 21 and 25. See [COMPATIBILITY.md](COMPATIBILITY.md) for what is verified.

### If You Used an Earlier Snapshot

Record a new baseline right after the update. The graph file has `schemaVersion` 5, the coverage file 4, and the test owners file and the plan (`selection.json`) 3. The gate can't read a baseline with older versions: until you record again, every run is a full run, and nothing is compared with the old baseline, so a missing or newly disabled test does not fail the gate. `testGateVerify` refuses a plan that an earlier snapshot made. An edit of an existing test no longer requires all tests by default.
