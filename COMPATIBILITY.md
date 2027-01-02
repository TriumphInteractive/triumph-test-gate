# Compatibility

**Target** means that the project is built for this version. **Verified** means that a test in this repository passed with it in hosted CI, on a revision that you can look up. Nothing else counts as support.

## Targets

One release line targets both lanes. Published modules compile for Java 21 and against the lower lane.

| Lane | Grails | Spring Boot | Groovy | Spock | JUnit |
| --- | --- | --- | --- | --- | --- |
| `grails8` | 8.0.2, 8.1.1 | 4.1.3 (without Grails: 4.1.4) | 5.1.4 | 2.4-groovy-5.0 | 6.0.3 |
| `grails9` | 9.0.0-M1 | 4.2.0 (without Grails: 4.2.1) | 6.0.1 | 2.5-groovy-6.0 | 6.1.3 |

| Dimension | Target |
| --- | --- |
| Gradle | 9.x. The configuration cache is supported, and not required |
| Java | 21 and 25, for Gradle itself and for the tests: the plugin does not load on an older one. Java 25 needs Gradle 9.1 or later |
| Operating systems | Linux and Windows |
| Languages | Java and Groovy. Kotlin classes are mapped like all others, but no fixture application covers Kotlin. There is no source-level verifier for Kotlin tests, so by default the gate warns about every edit of an existing Kotlin test file; with `enforceAppendOnlyTestEdits = true` the edit escalates to all tests instead |
| Test engines | JUnit Jupiter and Spock, on the JUnit Platform |
| Template engines | Thymeleaf, FreeMarker, and Mustache with Spring Boot, and GSP with Grails |

Grails 9.0.0-M1 is a milestone, so its API can still change.

## Verified

| Combination | Evidence |
| --- | --- |
| Linux (`ubuntu-24.04`), Java 21 and Java 25, Gradle 9.x (`check` with `--configuration-cache`) | Commit [`0837cab`](https://github.com/TriumphInteractive/triumph-test-gate/commit/0837cab), [Verification run 53197516717](https://github.com/TriumphInteractive/triumph-test-gate/actions/runs/53197516717) |
| Windows (`windows-2025`), Java 21 and Java 25, Gradle 9.x (`check` with `--configuration-cache`) | Commit [`0837cab`](https://github.com/TriumphInteractive/triumph-test-gate/commit/0837cab), [Verification run 53197516717](https://github.com/TriumphInteractive/triumph-test-gate/actions/runs/53197516717) |
| Lane `grails8` (Spring Boot 4.1.4; Grails 8.1.1 with Spring Boot 4.1.3; Groovy 5.1.4; Spock 2.4; JUnit 6.0.3): all four fixture catalogs (`spring-boot-app`, `spring-boot-projects`, `grails-app`, `grails-projects`) and `proveKillSwitch` on `ubuntu-24.04`, Java 21 | Commit [`0837cab`](https://github.com/TriumphInteractive/triumph-test-gate/commit/0837cab), [Verification run 53197516717](https://github.com/TriumphInteractive/triumph-test-gate/actions/runs/53197516717) |
| Lane `grails9` (Spring Boot 4.2.1; Grails 9.0.0-M1 with Spring Boot 4.2.0; Groovy 6.0.1; Spock 2.5; JUnit 6.1.3): all four fixture catalogs (`spring-boot-app`, `spring-boot-projects`, `grails-app`, `grails-projects`) and `proveKillSwitch` on `ubuntu-24.04`, Java 21 | Commit [`0837cab`](https://github.com/TriumphInteractive/triumph-test-gate/commit/0837cab), [Verification run 53197516717](https://github.com/TriumphInteractive/triumph-test-gate/actions/runs/53197516717) |

Add or update rows only with a link to a green hosted CI run and its revision. Hosted CI runs the hand-written fixture catalogs and kill-switch drills; cross-checked catalogs, generated mutants, and build-time measurements are documented in [docs/PROOF-REPORT.md](docs/PROOF-REPORT.md).

## Not Supported

- Grails 7 and older, Spring Boot 3 and older
- Gradle 8 and older, Java 17 and older
- Maven
- JUnit 4 without a JUnit Platform engine, and TestNG
- Test classes that run in parallel within one JVM, while recording a baseline
- Android and Kotlin Multiplatform

The [known limitations](docs-site/modules/ROOT/pages/known-limitations.adoc) have the complete list of setups that do not work.
