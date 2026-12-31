# Proof Report

The numbers come from the harness in [`test-gate-fixtures`](../test-gate-fixtures). The mutation proof, the kill-switch drill, and the tests of the project ran at commit `b89aa17` (0.1.0-SNAPSHOT), on 2026-12-30.
The builds with several projects and the times in section 2 are newer: commit `24e9c9b`, 2026-12-31.
All runs were local. None of them is a hosted CI run, so no version counts as verified yet, see [`COMPATIBILITY.md`](../COMPATIBILITY.md).

Environment: Windows 11, 16 logical processors, 64 GB, Gradle 9.9.4, Java 21.0.11. All runs used 8 of the processors, at low priority, and the mutation proof 3 mutants at a time.

The tests of the project (`./gradlew check --rerun-tasks`) had 2,877 results each on Java 21 and on Java 25, and none failed. On Java 21, 4 were skipped, because they need
symbolic links or file permissions that this machine does not offer. On Java 25, 9 more were skipped, because Gradle 9.0.0 does not run on it.

| Lane | Spring app | Grails app |
| --- | --- | --- |
| `grails8` | Spring Boot 4.1.4 | Grails 8.1.1, Spring Boot 4.1.3 |
| `grails9` | Spring Boot 4.2.1 | Grails 9.0.0-M1, Spring Boot 4.2.0 |

## 1. Does the Subset Contain Every Failing Test?

The harness records a baseline, applies one mutant at a time, and lets the gate decide. If the decision is `SCOPED`, it then runs the complete
suite without the gate. Each test class that fails there must have been selected, otherwise the mutant counts as escaped.
If the decision is `FULL`, the harness checks only the decision and runs no test.

- **Catalog:** mutants written by hand, with a known expected decision. A `SCOPED` one must also fail in the selected tests, and a boundary change must be `FULL`.
- **Generated:** derived from the main sources: a method throws, a string, number, or boolean constant changes, or a text in a template changes. There is no expected decision, and `FULL` counts as safe.

| App | Lane | Set | Mutants | `SCOPED` | of these, broke a test | `FULL` | Escaped | Average share of test classes selected (`SCOPED` only) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| spring-boot-app | `grails8` | catalog | 59 | 31 | 31 | 28 | 0 | 12% |
| spring-boot-app | `grails9` | catalog | 59 | 31 | 31 | 28 | 0 | 12% |
| grails-app | `grails8` | catalog | 34 | 23 | 23 | 11 | 0 | 17% |
| grails-app | `grails9` | catalog | 34 | 23 | 23 | 11 | 0 | 17% |
| spring-boot-app | `grails8` | generated | 334 | 195 | 165 | 139 | 0 | 11% |
| spring-boot-app | `grails9` | generated | 334 | 195 | 165 | 139 | 0 | 11% |
| grails-app | `grails8` | generated | 170 | 110 | 84 | 60 | 0 | 20% |
| grails-app | `grails9` | generated | 170 | 110 | 84 | 60 | 0 | 20% |

Both lanes run the same mutants. The rows add up to 1,194 mutant runs: 718 `SCOPED`, 476 `FULL`, and 0 escaped.
Only the 606 `SCOPED` mutants that broke a test are evidence for the selection. The other 112 broke none, so nothing was there to be missed.

Every decision was made at `b89aa17`. Of the 718 complete runs without the gate, 338 ran at this commit, and 380 came from the archive of a run at `f8395c1`
(`-PproofArchive`): same mutant, same files of the fixture, same Java and Gradle, and no gate in such a run. As a control, 15 archived runs were repeated, and had the same result.

The generated set of the Grails app in lane `grails9` needed a second attempt. The first one was stopped by hand after 111 of 170 mutants, because other builds took the whole machine: 8 mutants
ended without a plan, and one was reported as escaped. In that run, HTTP requests had timed out in a test that does not use the changed method. The run was discarded and repeated,
and the test passed. 49 other complete runs of the first attempt were kept, and are part of the 338.

The Spring app has 44 test classes, the Grails app 27. Every generated mutant compiled.

### Builds With Several Projects

Two more fixtures have an application with the gate, a project that it uses, and one that it does not use. In `spring-boot-projects` the application uses a library with beans, templates, and
plain classes, in `grails-projects` a Grails plugin with services, a tag library, a controller, a domain class, and pages. The mutants are edits in these other projects, and a few in the application.
These runs are newer than the rest of this section: commit `24e9c9b`, 2026-12-31, every complete run live.

| App | Lane | Set | Mutants | `SCOPED` | of these, broke a test | `FULL` | Escaped | Average share of test classes selected (`SCOPED` only) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| spring-boot-projects | `grails8` | catalog | 28 | 17 | 12 | 11 | 0 | 14% |
| spring-boot-projects | `grails9` | catalog | 28 | 17 | 12 | 11 | 0 | 14% |
| grails-projects | `grails8` | catalog | 28 | 21 | 16 | 7 | 0 | 21% |
| grails-projects | `grails9` | catalog | 28 | 21 | 16 | 7 | 0 | 21% |

The `SCOPED` mutants that broke no test are edits that no test has to do with, such as a comment, an unused class, a test of the library, or the project that nothing uses. The gate selected no test for them.
The applications have 9 and 10 test classes, so the shares say little about a larger suite. There was no generated set for these fixtures.

## 2. What Does It Cost?

Commit `24e9c9b`, 2026-12-31. Median and range of 3 rounds in lane `grails8`. One private, warm Gradle daemon, rotating order, 8 of the 16 processors at low priority,
4 Gradle workers, and no other build of this project on the machine. "Build" is the time from the start of the Gradle command to its exit.

| App | Variant | Build, median | Range | Compared to plain |
| --- | --- | --- | --- | --- |
| spring-boot-app | plain test run | 32.1 s | 32.0 to 32.5 s | |
| spring-boot-app | recording a baseline | 37.2 s | 36.6 to 37.4 s | +16% |
| spring-boot-app | `forkEvery = 1`, no recording | 384.4 s | 383.1 to 386.5 s | 12.0 times |
| spring-boot-app | gate after a small edit, 5 of 44 classes | 28.3 s | 28.1 to 28.6 s | -12% |
| grails-app | plain test run | 57.5 s | 57.5 to 58.7 s | |
| grails-app | recording a baseline | 69.0 s | 68.4 to 75.1 s | +20% |
| grails-app | `forkEvery = 1`, no recording | 413.5 s | 413.4 to 414.0 s | 7.2 times |
| grails-app | gate after a small edit, 4 of 27 classes | 67.9 s | 65.9 to 68.0 s | +18% |

**For these small suites the gate saves little time (Spring) or costs time (Grails).** Test tasks alone went from 30.5 to 16.5 s (Spring) and from 52.4 to 36.1 s (Grails),
because the remaining tests still have to start an application context. The rest of the gated build includes compiling the edit, which the plain
run did not have to do, and the engine: graph, plan, and verify took about 5.1 s (Spring) and 7.9 s (Grails). A saving can only be expected
when the skipped tests take much longer than that. This report has no measurement of such a suite.

The Grails measurement needed a second attempt, because the first one lost its Gradle daemon. The table has only the second one.
Earlier versions of this report had shorter times, taken with smaller suites and other settings. They cannot be compared with these.

## 3. Kill-Switch Drill

`proveKillSwitch` lets the gate miss a failure on purpose, and checks that the switch trips, forces full runs, survives `clean`, and is cleared
only with a reason. All 49 checks passed in lane `grails8` and in lane `grails9`, at commit `b89aa17`.

## 4. What This Does Not Show

- Four small builds are not your application. Run the gate in shadow mode on your own suite first.
- Every generated mutant changes one place in one file.
- Known gaps are listed in [known limitations](../docs-site/modules/ROOT/pages/known-limitations.adoc).

## 5. Repeat It

```bash
./gradlew publishToTestMavenRepo
./gradlew :test-gate-fixtures:proveMutations -Papp=spring-boot-app -Plane=grails8 -PcrossCheck=true
./gradlew :test-gate-fixtures:proveMutations -Papp=spring-boot-app -Plane=grails8 -Pgenerated=true
./gradlew :test-gate-fixtures:measureRecording -Papp=spring-boot-app -Plane=grails8
./gradlew :test-gate-fixtures:proveKillSwitch -Plane=grails8
```

Apps: `spring-boot-app`, `grails-app`, and for the catalogs also `spring-boot-projects` and `grails-projects`. Lanes: `grails8`, `grails9`.
