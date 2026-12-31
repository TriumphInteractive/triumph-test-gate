# Proof Report

The numbers come from the harness in [`test-gate-fixtures`](../test-gate-fixtures). The mutation proof, the kill-switch drill, and the tests of the project ran at commit `b89aa17` (0.1.0-SNAPSHOT), on 2026-12-30.
The times in section 2 are older: commit `22a5dba`, 2026-12-24.
All runs were local. None of them is a hosted CI run, so no version counts as verified yet, see [`COMPATIBILITY.md`](../COMPATIBILITY.md).

Environment: Windows 11, 16 logical processors, 64 GB, Gradle 9.9.4, Java 21.0.11. The runs at `b89aa17` used 8 of the processors, at low priority, and 3 mutants at a time.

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
These runs are newer than the rest of this section: commit `219aeb3`, 2026-12-30, every complete run live.

| App | Lane | Set | Mutants | `SCOPED` | of these, broke a test | `FULL` | Escaped | Average share of test classes selected (`SCOPED` only) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| spring-boot-projects | `grails8` | catalog | 28 | 17 | 12 | 11 | 0 | 14% |
| spring-boot-projects | `grails9` | catalog | 28 | 17 | 12 | 11 | 0 | 14% |
| grails-projects | `grails8` | catalog | 26 | 21 | 16 | 5 | 0 | 21% |
| grails-projects | `grails9` | catalog | 26 | 21 | 16 | 5 | 0 | 21% |

The `SCOPED` mutants that broke no test are edits that no test has to do with, such as a comment, an unused class, a test of the library, or the project that nothing uses. The gate selected no test for them.
The applications have 9 and 10 test classes, so the shares say little about a larger suite. There was no generated set for these fixtures.

## 2. What Does It Cost?

These times were taken at `22a5dba` and not repeated for the current code. The applications had 31 and 23 test classes then.

Median and range of 3 rounds in lane `grails8`. One private, warm Gradle daemon, rotating order, and no other build on the machine.
"Build" is the time from the start of the Gradle command to its exit.

| App | Variant | Build, median | Range | Compared to plain |
| --- | --- | --- | --- | --- |
| spring-boot-app | plain test run | 12.2 s | 11.9 to 12.2 s | |
| spring-boot-app | recording a baseline | 12.9 s | 12.7 to 12.9 s | +5% |
| spring-boot-app | `forkEvery = 1`, no recording | 130.5 s | 130.0 to 130.8 s | 10.7 times |
| spring-boot-app | gate after a small edit, 4 of 31 classes | 11.6 s | 11.5 to 11.6 s | -5% |
| grails-app | plain test run | 27.8 s | 27.5 to 28.3 s | |
| grails-app | recording a baseline | 31.8 s | 31.0 to 33.1 s | +14% |
| grails-app | `forkEvery = 1`, no recording | 168.2 s | 165.6 to 171.3 s | 6.1 times |
| grails-app | gate after a small edit, 5 of 23 classes | 32.6 s | 31.1 to 32.8 s | +17% |

**For these small suites the gate saves little or no time.** Test tasks alone went from 11.2 to 6.3 s (Spring) and from 25.1 to 18.9 s (Grails),
because the remaining tests still have to start an application context. The rest of the gated build includes compiling the edit, which the plain
run did not have to do, and the engine: graph, plan, and verify took about 2.0 s (Spring) and 3.2 s (Grails). A saving can only be expected
when the skipped tests take much longer than that. We have not measured such a suite.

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
