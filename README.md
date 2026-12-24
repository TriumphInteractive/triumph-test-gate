# Triumph Test Gate

Test selection and release gating for Gradle builds of Java, Groovy, Spring Boot, and Grails projects. It runs the tests that a Git diff can affect, and the complete suite whenever it can't be sure.

> **Status:** in development. Nothing is released, and no version combination is verified yet. See [COMPATIBILITY.md](COMPATIBILITY.md).

## What It Does

1. **Records** which project methods each test class enters, in one complete run on a clean commit. The result is a sealed baseline.
2. **Plans**: compares the working tree with the baseline commit, and combines the recording with a static dependency graph of the compiled classes, templates, tag libraries, and routes.
3. **Runs** the selected tests, or everything if a rule escalates. Every escalation has a [reason code](docs-site/modules/ROOT/pages/escalations.adoc).
4. **Verifies** that exactly the planned tests ran and passed on the sources that were planned, and writes a receipt.

Three properties set the design apart from a fast pull request filter:

- **Shared Spring contexts stay shared while recording.** Code that runs while a context starts is recorded separately, by method, so there is no need for one JVM per test class.
- **Views are part of the graph.** A changed Thymeleaf or FreeMarker template, GSP, or tag library leads to the tests that use it. Shared layouts and URL mappings escalate.
- **It fails closed.** A missing or damaged baseline, an unknown file, a weakened test, or a changed boot method means a full run. There is no option to turn that off.

It is honest about the cost: configuration, migrations, security code, layouts, and code that ran at context startup escalate on purpose. It is fast when a change is really local. Read the [known limitations](docs-site/modules/ROOT/pages/known-limitations.adoc) before you rely on a scoped run for a release.

## Targets

| Dimension | Target |
| --- | --- |
| Spring Boot | 4.1 and 4.2 |
| Grails | 8 and 9 |
| Gradle | 9.x, with the configuration cache |
| Java | 21 and 25 |
| Test engines | JUnit Jupiter and Spock, on the JUnit Platform |
| Languages | Java and Groovy. Kotlin classes are mapped too, but edits of Kotlin tests always escalate, and no fixture application covers Kotlin |

Spring Boot 3 and Grails 7 are not supported. A target is not a verified version.

## Proof and Measurements

A [mutation proof](docs-site/modules/ROOT/pages/contributing.adoc) changes two fixture applications in both lanes and checks that the gate misses no failing test. At commit `22a5dba`, 762 mutants were run locally, and none escaped: 450 were scoped, 312 led to a full run.

Recording a baseline took 5% (Spring) and 14% (Grails) longer than a plain test run. After a small edit, the gated build took 5% less time (Spring) and 17% more time (Grails): these suites are too small to gain from skipping tests. The [proof report](docs/PROOF-REPORT.md) has the method, all results, and what they do not show.

## Setup

```groovy
plugins {
    id 'com.triumphinteractive.test-gate' version '0.1.0' // not released yet
    id 'com.triumphinteractive.test-gate.spring-boot' version '0.1.0' // only for Spring Boot
    // id 'com.triumphinteractive.test-gate.grails' version '0.1.0' // Grails, instead of spring-boot
}

testGate {
    mode = 'shadow' // 'preflight' | 'shadow' | 'authoritative' (default)

    policy {
        alwaysFullRun {
            paths '**/pricing/rules/**'
        }
        canaries = ['com.example.LoginFlowSpec']
    }
}
```

The project needs `mavenCentral()` in its repositories, `useJUnitPlatform()` on its test tasks, and `.gradle/` and `build/` in `.gitignore`. All options have defaults; see [configuration](docs-site/modules/ROOT/pages/configuration.adoc).

```bash
# On the main branch, with a clean checkout: record a baseline
./gradlew testGateMergeCoverage -PtestGateCollect=true

# On a change: select, run, verify, and write build/test-gate/receipt.json
./gradlew testGateVerify

# Why does this file affect this test?
./gradlew testGateExplain --file src/main/java/com/example/OrderService.java --test com.example.OrderSpec
```

A plain `./gradlew test` is not changed by the plugin. Start in `shadow` mode, which runs everything and reports what a selection would have missed. Refresh the baseline often: the diff always starts at the baseline commit, so a changed migration or configuration file keeps escalating until there is a newer baseline. See [CI setup](docs-site/modules/ROOT/pages/ci-setup.adoc).

## Documentation

- [Getting started](docs-site/modules/ROOT/pages/getting-started.adoc), [CI setup](docs-site/modules/ROOT/pages/ci-setup.adoc), [escalations](docs-site/modules/ROOT/pages/escalations.adoc), [known limitations](docs-site/modules/ROOT/pages/known-limitations.adoc)
- [Setup skill for coding agents](skills/triumph-test-gate-setup/SKILL.md)
- [Architecture](docs/ARCHITECTURE.md), [module contracts](docs/CONTRACTS.md), [implementation plan](docs/IMPLEMENTATION-PLAN.md), [market landscape](docs/MARKET-LANDSCAPE.md)
- [Contributing](CONTRIBUTING.md), [security and threat model](SECURITY.md), [releasing](RELEASING.md), [changelog](CHANGELOG.md)

## License

[Apache License 2.0](LICENSE)
