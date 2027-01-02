# Triumph Test Gate

Test selection and release gating for Gradle builds of Java, Groovy, Spring Boot, and Grails projects. It runs the tests that a Git diff can affect, and the complete suite whenever it can't be sure.

> **Status:** milestone `1.0.0-M1` is cut for Maven Central (and `1.0.0-SNAPSHOT` is published to Maven Central Snapshots); final `1.0.0` is not released yet. All 13 hosted CI verification jobs and all 16 hosted generated-mutant shards passed at commit `adb1f9f` ([Verification](https://github.com/TriumphInteractive/triumph-test-gate/actions/runs/53221649348), [Generated mutants](https://github.com/TriumphInteractive/triumph-test-gate/actions/runs/53235548468)). See [COMPATIBILITY.md](COMPATIBILITY.md).

## What It Does

1. **Records** which project methods each test class enters, in one complete run on a clean commit. The result is a sealed baseline.
2. **Plans**: compares the working tree with the baseline commit, and combines the recording with a static dependency graph of the compiled classes, templates, tag libraries, and routes.
3. **Runs** the selected tests, or everything if the change requires it. Every such decision has a [reason code](docs-site/modules/ROOT/pages/escalations.adoc).
4. **Verifies** the run: every planned test class ran, no test failed, a scoped run ran nothing else, no test of the baseline is newly skipped, none is missing without an edit that explains it, and the sources are still those of the plan. Then it writes a receipt. An edit of a test can explain a missing one, so review such edits. [How it works](docs-site/modules/ROOT/pages/how-it-works.adoc#verification) lists the checks and what they accept.

Three properties set the design apart from a filter for pull requests:

- **Shared Spring contexts stay shared while recording.** Code that runs while a context starts is recorded separately, by method, so there is no need for one JVM per test class.
- **Views are part of the graph.** A changed Thymeleaf, FreeMarker, or Mustache template, GSP, or tag library leads to the tests that use it. Shared layouts and URL mappings require all tests.
- **It fails closed.** A missing or damaged baseline or an unknown file means a full run. An edited test runs with everything else that the change affects, and the gate warns that somebody has to review the edit. A changed startup method runs [all tests of the test tasks that ran it at startup](docs-site/modules/ROOT/pages/escalations.adoc#startup-code). The few options that trade full runs for risk are off by default.

The cost: build files, configuration, migrations, security code, layouts, and new members of Spring beans require all tests on purpose. A change of code that ran at context startup requires all tests of the test tasks that ran it. Only a change that is really local stays scoped. Read the [known limitations](docs-site/modules/ROOT/pages/known-limitations.adoc) before you rely on a scoped run for a release.

## Targets

| Dimension | Target |
| --- | --- |
| Spring Boot | 4.1 and 4.2 |
| Grails | 8 and 9 |
| Gradle | 9.x. The configuration cache is supported, and not required |
| Java | 21 and 25, for Gradle itself and for the tests. Java 25 needs Gradle 9.1 or later |
| Test engines | JUnit Jupiter and Spock, on the JUnit Platform |
| Template engines | Thymeleaf, FreeMarker, and Mustache with Spring Boot, and GSP with Grails |
| Languages | Java and Groovy. Kotlin classes are mapped too, but no fixture application covers Kotlin. There is no source-level verifier for Kotlin tests, so by default the gate warns about every edit of an existing Kotlin test file; with `enforceAppendOnlyTestEdits = true` the edit escalates to all tests instead |

Spring Boot 3 and Grails 7 are not supported. A target is not a verified version.

## Proof and Measurements

A [mutation proof](docs-site/modules/ROOT/pages/contributing.adoc) changes four fixture applications (two single-project and two multi-project) in both lanes and checks that the gate misses no failing test. At commit `24e9c9b`, 1,306 mutant runs were made locally (1,194 single-project and 112 multi-project, the same mutants in both lanes), and none escaped: 802 were decided as scoped runs, of which 670 broke a test, and 504 as full runs. For a full run, the harness checks only the decision and does not run the tests.

At commit `24e9c9b`, recording a baseline took 16% (Spring) and 20% (Grails) longer than a plain test run. After a small edit, the gated build took 12% less time (Spring) and 18% more time (Grails): these suites are too small to gain much from skipping tests. The [proof report](docs/PROOF-REPORT.md) has the method, all results, and what they do not show.

## Setup

### Release versions

Once `1.0.0` is published to the Gradle Plugin Portal and Maven Central:

```groovy
plugins {
    id 'com.triumphinteractive.test-gate' version '1.0.0' // not released yet
    id 'com.triumphinteractive.test-gate.spring-boot' version '1.0.0' // only for Spring Boot
    // id 'com.triumphinteractive.test-gate.grails' version '1.0.0' // Grails, instead of spring-boot
}
```

### Snapshot versions

`1.0.0-SNAPSHOT` is published to Maven Central Snapshots from `1.0.x`. Add the snapshots repository in two places so Gradle can resolve both the plugin markers and the engine/recorder modules:

```groovy
// settings.gradle
pluginManagement {
    repositories {
        maven {
            url = 'https://central.sonatype.com/repository/maven-snapshots/'
            mavenContent { snapshotsOnly() }
        }
        gradlePluginPortal()
    }
}
```

```groovy
// build.gradle (or dependencyResolutionManagement.repositories in settings.gradle)
plugins {
    id 'com.triumphinteractive.test-gate' version '1.0.0-SNAPSHOT'
    id 'com.triumphinteractive.test-gate.spring-boot' version '1.0.0-SNAPSHOT' // only for Spring Boot
    // id 'com.triumphinteractive.test-gate.grails' version '1.0.0-SNAPSHOT' // Grails, instead of spring-boot
}

repositories {
    maven {
        url = 'https://central.sonatype.com/repository/maven-snapshots/'
        mavenContent { snapshotsOnly() }
    }
    mavenCentral()
}
```

Pass `--refresh-dependencies` to pick up a newer snapshot build. Snapshots can change behavior or baseline formats between commits; record a fresh baseline after updating.

No `testGate` block is needed. The project needs Gradle 9 that runs on Java 21 or 25, a Git repository with the `git` command on the `PATH`, `mavenCentral()` in its repositories, `useJUnitPlatform()` on its test tasks, and `.gradle/` and `build/` in `.gitignore`. All options have defaults; see [configuration](docs-site/modules/ROOT/pages/configuration.adoc).

```bash
# On the main branch, with a clean checkout: record a baseline
./gradlew testGateMergeCoverage -PtestGateCollect=true

# In the first weeks: run everything, and check what a selection would have missed
./gradlew testGateVerify -PtestGateMode=shadow

# On a change: select, run, verify, and write build/test-gate/receipt.json
./gradlew testGateVerify

# Before a release, right after the gate has passed in the same CI job
./gradlew testGateCheckReceipt --commit "$(git rev-parse HEAD)" --accept-mode authoritative

# Why does this file affect this test?
./gradlew testGateExplain --file src/main/java/com/example/OrderService.java --test com.example.OrderSpec
```

[Getting started](docs-site/modules/ROOT/pages/getting-started.adoc) has every step with the output to expect, including snapshot usage and building from source.

- A plain `./gradlew test` is not changed by the plugin.
- The mode is the Gradle property `testGateMode`: `shadow`, `preflight`, or `authoritative`, which is the default. Start in `shadow` mode, which runs everything and reports what a selection would have missed.
- If everything runs, the output begins with `FULL:` and a reason code. [Escalations](docs-site/modules/ROOT/pages/escalations.adoc) has one entry for each code, with what to do.
- Refresh the baseline often. The diff always starts at the baseline commit, so a changed build file, migration, or configuration file requires all tests until there is a newer baseline. A baseline narrows runs only on the operating system, Gradle version, and exact Java that recorded it. See [CI setup](docs-site/modules/ROOT/pages/ci-setup.adoc).
- A test that reads files of the repository with its own code must be declared in `sourceReadingTests`. Architecture tests with ArchUnit and similar libraries need no entry.
- A green build is not enough for a release: let the release job run the gate, and then `testGateCheckReceipt`. See [receipts in CI](docs-site/modules/ROOT/pages/ci-setup.adoc#receipts) for what the job must not do.
- If the gate is red, see [troubleshooting](docs-site/modules/ROOT/pages/troubleshooting.adoc).

## Documentation

- Use: [getting started](docs-site/modules/ROOT/pages/getting-started.adoc), [CI setup](docs-site/modules/ROOT/pages/ci-setup.adoc), [troubleshooting](docs-site/modules/ROOT/pages/troubleshooting.adoc)
- Reference: [configuration](docs-site/modules/ROOT/pages/configuration.adoc), [escalations](docs-site/modules/ROOT/pages/escalations.adoc), [files and receipts](docs-site/modules/ROOT/pages/files.adoc), [known limitations](docs-site/modules/ROOT/pages/known-limitations.adoc), [compatibility](COMPATIBILITY.md)
- Background: [how it works](docs-site/modules/ROOT/pages/how-it-works.adoc), [comparison with other tools](docs-site/modules/ROOT/pages/comparison.adoc), [proof report](docs/PROOF-REPORT.md)
- [Setup skill for coding agents](skills/triumph-test-gate-setup/SKILL.md)
- [Architecture](docs/ARCHITECTURE.md), [module contracts](docs/CONTRACTS.md), [implementation plan](docs/IMPLEMENTATION-PLAN.md), [market landscape](docs/MARKET-LANDSCAPE.md)
- [Contributing](CONTRIBUTING.md), [security and threat model](SECURITY.md), [releasing](RELEASING.md), [changelog](CHANGELOG.md)

## License

[Apache License 2.0](LICENSE)
