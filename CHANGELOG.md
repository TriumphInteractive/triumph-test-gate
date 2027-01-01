# Changelog

This project follows [Semantic Versioning](https://semver.org/). Before `1.0.0`, minor releases can break the DSL and the file formats.

## Unreleased

**After an update of the gate, record a new baseline right away.** If the format of the baseline changed, the new version cannot read the old one: until you record again, every run is a full run, and nothing is compared with the old baseline, so a missing or newly disabled test does not fail the gate. The graph file now has `schemaVersion` 5, the coverage file has 4, and the test owners file has 3, so this holds for baselines of earlier snapshots.

**An edited test no longer requires all tests.** `policy.alwaysFullRun.enforceAppendOnlyTestEdits` is `false` by default. The tests that the edit can affect run, and the plan, the verification, and the receipt warn about the edit. Set the option to `true` for the earlier behavior.

**The plan (`selection.json`) now has `schemaVersion` 3.** `testGateVerify` refuses a plan that an earlier snapshot made. In a full run, a test task that has classes but no test that the gate knows must now finish too: if an action ends it before its tests, the gate fails with `TASK_NOT_EXECUTED`. A task whose patterns leave out all of its class files, although classes are selected for it, no longer fails for that.

Nothing has been released yet. The first planned version is `0.1.0`:

- Test selection from a static bytecode graph and method-entry recordings per test class. `policy.bodyChanges` chooses how far a change reaches: with `'recorded'` the recording alone decides about changed method bodies and pages, and the walk from other changes ends at the first classes and pages that ran in the recording. With `'graph'` every connection counts.
- Spring Boot adapter: method-level boot isolation with shared contexts, observed by the recorder without a Spring test listener or context customizer, and view graphs.
- A test class that compiles its own version of a project class with Groovy, as a test of an upgrade does, no longer refuses the recording. It runs in every gate run, with the reason `COMPILES_PROJECT_CLASS`. The recording is still refused if a shared context or a library can keep what such a version computed.
- Builds with several projects: a gate also covers the projects that its test tasks use, so a change in a library selects tests like a change in the project itself. A new or changed `.java` or `.groovy` source of a project that no gated test task uses runs nothing. Deleted source files of any other project, all other files of an unused one, and build logic still run everything. The pages of a Grails plugin in the build select tests like those of the application. Two different classes with one name in these projects now fail `testGateGraph`. The first run against a baseline of an earlier snapshot is a full run if the tests use another project.
- Split recordings: `testGateListTests`, `testGateRecordPart`, and `testGateMergeParts` make one baseline from a recording that is divided over several builds.
- Gate runs in parts: `testGateStartParts`, `testGateRunPart`, and `testGateVerifyParts` divide the tests of one plan over several builds and give one verdict.
- Grails adapter: GSP, layout, tag library, and URL mapping graphs.
- Fail-closed policy with reason codes, warnings about edited tests, sealed baselines, content-bound receipts, shadow mode, and a kill-switch.
- Concise Markdown summaries (`build/test-gate/summary.md`) written by `testGatePlan`, `testGateVerify`, and `testGateVerifyParts`, and automatically appended to `GITHUB_STEP_SUMMARY` on GitHub Actions.
- Targets: Grails 8 and 9, Spring Boot 4.1 and 4.2, Gradle 9, Java 21 and 25. See [COMPATIBILITY.md](COMPATIBILITY.md) for what is verified.
