# Triumph Test Gate

> **Run fewer tests. Prove it's safe.**
>
> Deterministic, fail-closed test impact selection and authoritative release gating for Gradle JVM, Spring Boot, and Grails projects.

---

## What It Is

**Triumph Test Gate** (`com.triumphinteractive.test-gate`) is an open-source, self-hosted Gradle plugin suite that narrows large unit, integration, and browser test suites to the exact tests affected by a Git diff—**without guessing, without paid SaaS servers, and without sacrificing release-gate rigor.**

Unlike probabilistic/ML test-selection products (which trade completeness for speed) or basic PR-loop plugins (which break down on shared Spring contexts or disclaim release-gate use), Triumph Test Gate is designed from day one to:

1. **Preserve shared-context speed on Spring Boot & Grails suites** — isolates `@SpringBootTest` context startup, `@DirtiesContext` reboots, LRU context-cache evictions, and in-flight async servlet traffic into a separate `bootSet` without forcing `forkEvery = 1`.
2. **Combine static bytecode graphs + framework view/route graphs + per-test dynamic JaCoCo coverage** — catching compile-time references, dynamic/reflection dispatch, template partials, tag libraries, and URL routes alike.
3. **Fail closed for authoritative release gates** — cryptographically seals coverage baselines and selection receipts, verifies exact test-execution inventory reconciliation, escalates risky diffs (boot-touched classes, SQL/migrations, security, layouts, build/config changes, weakened test suites) to a full run automatically, and enforces a durable shadow-mode kill-switch whenever a full run catches an unselected failure.

---

## Target Compatibility Baseline

Keeping a modern baseline eliminates legacy compatibility shims (`JUnit 4`, `javax.*`, pre-configuration-cache Gradle 6/7 APIs, old Groovy 3/4 internals) while serving the active enterprise JVM ecosystem:

| Dimension | Baseline Target |
|---|---|
| **Namespace / Group** | `com.triumphinteractive.testgate` |
| **Plugin IDs** | `com.triumphinteractive.test-gate`, `com.triumphinteractive.test-gate.spring-boot`, `com.triumphinteractive.test-gate.grails` |
| **Java** | Java 21+ (tested on Java 21 LTS and Java 25 LTS) |
| **Gradle** | Gradle 9.x+ (Gradle 8.14+ on Java 21 where compatible; configuration-cache clean) |
| **JVM Languages** | Java, Kotlin, Groovy |
| **Test Engines** | JUnit Platform (JUnit Jupiter 5/6) & Spock 2.4+ |
| **Spring Boot Adapter** | Spring Boot 3.4+ & Spring Boot 4.x (Spring Framework 6 & 7 `TestContext`) |
| **Grails Adapter** | Grails 8.x+ |
| **License** | Apache-2.0 |

---

## Quick DSL Preview

```groovy
plugins {
    id 'com.triumphinteractive.test-gate' version '0.1.0'
    id 'com.triumphinteractive.test-gate.spring-boot' version '0.1.0'
    // Optional for Grails applications:
    // id 'com.triumphinteractive.test-gate.grails' version '0.1.0'
}

testGate {
    mode = 'authoritative' // 'preflight' | 'shadow' | 'authoritative'
    baseRef = 'origin/main'

    baseline {
        coverageFile = layout.projectDirectory.file('.test-gate/baseline/coverage.json')
        receiptFile = layout.projectDirectory.file('.test-gate/baseline/receipt.json')
        requireSealed = true
    }

    policy {
        failClosed = true
        alwaysFullRun {
            paths(
                'build.gradle*',
                'settings.gradle*',
                'gradle/**',
                '**/migrations/**',
                '**/db/changelog/**',
                '**/security/**',
                '**/application*.yml',
                '**/application*.properties',
            )
            // Any edit touching a class loaded during Spring context bootstrap escalates to FULL:
            escalateOnBootSetTouch = true
            // Any non-additive edit to an existing test file escalates to FULL:
            enforceAppendOnlyTestEdits = true
        }
        canaries = [
            'com.example.HealthEndpointSpec',
            'com.example.LoginFlowSpec',
        ]
    }

    shadow {
        killSwitchFile = layout.buildDirectory.file('test-gate/killswitch.json')
        tripOnMissedFailure = true
    }
}
```

---

## Planning & Design Documents

This directory contains the complete specification and implementation plan for building **Triumph Test Gate** from scratch:

- [`AGENTS.md`](AGENTS.md) — Engineering conventions, namespace rules, clean-room OSS rules, and quality gates for implementing agents.
- [`docs/MARKET-LANDSCAPE.md`](docs/MARKET-LANDSCAPE.md) — Verified open-source & commercial competitor analysis, exact market gap, and pitfalls to avoid.
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — Modular architecture, static/dynamic graph algorithms, Spring `ContextCacheMirror` boot-isolation design, Grails adapter design, fail-closed policy, AST test verifier, sealed receipts, and shadow kill-switch.
- [`docs/IMPLEMENTATION-PLAN.md`](docs/IMPLEMENTATION-PLAN.md) — Phased implementation roadmap, TestKit & fixture-repo proof harness, mutation-kill verification requirements, and publishing checklist.
