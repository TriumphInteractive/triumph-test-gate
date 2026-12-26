# Proof Report

The numbers of the mutation and the timing tables come from the harness in [`test-gate-fixtures`](../test-gate-fixtures), at commit `22a5dba` (0.1.0-SNAPSHOT), on 2026-12-24.
The kill-switch drill in section 3 ran at other commits, which it names.
All runs were local. None of them is a hosted CI run, so no version counts as verified yet, see [`COMPATIBILITY.md`](../COMPATIBILITY.md).

Environment: Windows 11, 16 logical processors, 64 GB, Gradle 9.9.4, Java 21.0.11.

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
| spring-boot-app | `grails8` | catalog | 33 | 17 | 17 | 16 | 0 | 18% |
| spring-boot-app | `grails9` | catalog | 33 | 17 | 17 | 16 | 0 | 18% |
| grails-app | `grails8` | catalog | 26 | 13 | 13 | 13 | 0 | 21% |
| grails-app | `grails9` | catalog | 26 | 13 | 13 | 13 | 0 | 21% |
| spring-boot-app | `grails8` | generated | 174 | 114 | 92 | 60 | 0 | 16% |
| spring-boot-app | `grails9` | generated | 174 | 114 | 92 | 60 | 0 | 16% |
| grails-app | `grails8` | generated | 148 | 81 | 62 | 67 | 0 | 21% |
| grails-app | `grails9` | generated | 148 | 81 | 62 | 67 | 0 | 21% |

Both lanes run the same mutants. The rows add up to 762 mutant runs: 450 `SCOPED`, 312 `FULL`, and 0 escaped.

The Spring app has 31 test classes, the Grails app 23. Every generated mutant compiled.

## 2. What Does It Cost?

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
only with a reason. It passed in lane `grails9` at commit `41cd6f1`. It also passed in `grails8`, but the commit of that run was not recorded, so that result can't be verified.
The drill was not repeated at `22a5dba`.

## 4. What This Does Not Show

- Two small applications are not your application. Run the gate in shadow mode on your own suite first.
- Every generated mutant changes one place in one file.
- Known gaps are listed in [known limitations](../docs-site/modules/ROOT/pages/known-limitations.adoc).
- The fixes made after the second external review have not been reviewed independently.

## 5. Repeat It

```bash
./gradlew publishToTestMavenRepo
./gradlew :test-gate-fixtures:proveMutations -Papp=spring-boot-app -Plane=grails8 -PcrossCheck=true
./gradlew :test-gate-fixtures:proveMutations -Papp=spring-boot-app -Plane=grails8 -Pgenerated=true
./gradlew :test-gate-fixtures:measureRecording -Papp=spring-boot-app -Plane=grails8
./gradlew :test-gate-fixtures:proveKillSwitch -Plane=grails8
```

Apps: `spring-boot-app`, `grails-app`. Lanes: `grails8`, `grails9`.
