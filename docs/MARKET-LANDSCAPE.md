# Market Landscape & Positioning (December 2026)

This document summarizes the verified open-source and commercial Test Impact Analysis (TIA) / Regression Test Selection (RTS) landscape in the JVM & Gradle ecosystem as of late December 2026, establishing the exact gap **Triumph Test Gate** is built to fill and the pitfalls it must avoid.

---

## 1. Executive Summary

- **Basic PR-loop Gradle test selection is no longer an empty niche.** Classic academic/legacy tools (`Ekstazi`, `STARTS`, `HyRTS`, `OpenClover`, `Skippy`, `Dropbox AffectedModuleDetector`) are mostly stalled, archived, or incompatible with Gradle 9 + Java 25 + Spock. However, a fresh wave of active 0.x open-source Gradle plugins (`Yoriwake`, `SAP Smart Test Picker`, `Tia`, `Affected Tests`, `BlastRadius`) already exists for general Java/Kotlin PR-loop test selection.
- **The genuine, underserved open-source gap is narrower, harder, and higher value:**
  > **A self-hosted, deterministic, fail-closed Gradle plugin built specifically for heavy Spring Boot & Grails integration suites**—preserving shared `@SpringBootTest` context reuse speed via first-class boot isolation (`ContextCacheMirror` + `@DirtiesContext` + LRU + async request handling), modeling framework template/view/route graphs (Spring MVC/Thymeleaf/Freemarker, Grails GSP/TagLibs/UrlMappings), and backing **authoritative release gates** with cryptographically sealed baselines, exact execution inventory reconciliation, AST append-only test verification, and a durable shadow-mode kill-switch.

---

## 2. Open-Source JVM / Gradle Landscape

| Tool | Maturity / Activity (Late 2026) | Technique & Stack | Where It Stops Short vs. Triumph Test Gate |
|---|---|---|---|
| **Yoriwake** (`zeuspizza/yoriwake`, Apache-2.0) | Very active (`0.10.x`) | Dynamic JaCoCo + JVM class/resource loads; Gradle 8.14–9.x, Java 21/25, JUnit 5 & Spock | Closest OSS peer. Shared Spring JVMs widen heavily; its Spring workaround is isolated capture (`forkEvery = 1`, ~4× recording cost). No template/view/route graph. Explicitly states optimistic mode is **not for release gates**. |
| **SAP Smart Test Picker** (`SAP/smart-test-picker`, Apache-2.0) | Active (snapshot/0.x) | Dynamic ASM/JaCoCo method map + strong inventory/shard completeness checks; Gradle 8–9 | Explicitly disclaims **shared cached web contexts** ("not generally supported") and in-JVM parallel attribution. No framework view graph or release-gate policy. |
| **Tia** (`mtgleeson/tiatesting`) | Active (`0.1.x`) | Dynamic JaCoCo + user-authored static path rules; Gradle 9, JUnit 5 & Spock | Sequential attribution only; no Spring boot isolation (`@DirtiesContext`/LRU/async); no framework view graph; not configuration-cache compatible. |
| **Affected Tests** (`vedanthvdev/affected-tests`) | Active (`2.x`) | Pure static JavaParser dependency graph; Gradle 9, Java 21+, JUnit 5 | Java-only (`.groovy` escalates to full suite); no dynamic coverage; no Spring context isolation; no view/template graphs. |
| **BlastRadius** | Active (`0.4.x`) | Agent class-load + 1–2 hop static/local heuristics | "Sound by default, not guaranteed"; no Spring/Grails/view/release-gate model. |
| **Spring Modulith** (1.3+ JUnit extension) | Actively maintained | Git diff + logical application modules & transitive module dependencies | Great when an app is strictly modularized with Spring Modulith, but operates at coarse module granularity—no per-test runtime coverage, no shared-context startup attribution, no view/route graphs, no release-gate receipts. |
| **Spring Test Smart Context** | Maintained | Groups tests sharing Spring contexts and closes contexts eagerly after final use | Complements rather than competes: optimizes context lifecycle speed, does not perform test impact selection or coverage ownership attribution. |
| **Module-level / Build-system tools** (`flo-health/AffectedModuleDetector`, `bazel-diff`, `buck2-change-detector`) | Active | Coarse Gradle subproject graph or Bazel/Buck2 target graphs | Inapplicable to large single-module or few-module Spring Boot / Grails monoliths where almost every change hits `:app`. |
| **Legacy / Academic** (`Ekstazi`, `STARTS`, `HyRTS`, `OpenClover`, `Skippy`, `Dropbox AMD`) | Stalled, archived, or broken on Gradle 9 | Maven/JUnit 3–4, legacy Groovy/Gradle APIs | Not viable drop-ins for Gradle 9 + Java 21/25 + Spring Boot 3/4 + Spock 2.4+. |

---

## 3. Commercial Offerings Comparison

| Product | Approach | Hosting & Pricing | Tradeoff vs. Triumph Test Gate |
|---|---|---|---|
| **Gradle Develocity PTS** | ML / probabilistic prediction | SaaS / BYOC / self-hosted enterprise (quote-only per committer) | Trades completeness for speed; requires Develocity server + multi-day training history; explicitly recommends running remaining tests later—no deterministic skip proof. |
| **CloudBees Smart Tests** *(ex-Launchable)* | AI / ML test ranking (no coverage) | Cloud SaaS (~$120/committer/yr or ~$15k/suite/yr) | Probabilistic ranking only; requires full suite later; no Spring/template adapter or deterministic proof. |
| **CQSE Teamscale TIA** | Deterministic coverage map | SaaS (€39/dev/mo) or Enterprise on-prem (€115/dev/mo) | Closest commercial model, but requires Teamscale server, vendor notes config/resource changes can be missed, lacks parallel/shared-Spring boot isolation, no Grails/GSP adapter. |
| **Datadog TIA** *(ex-Intelligent Test Runner)* | Deterministic file-coverage map + Bloom filters | Cloud SaaS ($20–$29/committer/mo) | Docs admit default config can skip tests on dependency, compiler, data, or external changes unless manually marked unskippable; SaaS lock-in; no framework template graph. |
| **SeaLights (Tricentis)** | Coverage + Conservative/Moderate/Aggressive pruning | Agent + Tricentis SaaS (quote-only) | Moderate/Aggressive modes intentionally incomplete; heavy enterprise calibration; no Grails/GSP adapter. |

---

## 4. Strategic Positioning Rules

1. **Never market Triumph Test Gate as "the first OSS Gradle TIA plugin."** Developers will immediately compare it to `Yoriwake` and `SAP Smart Test Picker`.
2. **Lead with the three differentiators nobody else combines:**
   - **Shared-context Spring Boot boot isolation** (fast shared contexts, not `forkEvery = 1`).
   - **Framework view/route/template adapters** (Spring MVC/Thymeleaf/Freemarker + Grails GSP/TagLibs/UrlMappings).
   - **Authoritative fail-closed release gates** (sealed baselines, exact execution inventory reconciliation, AST append-only test verification, shadow-mode kill-switch).
3. **Be radically honest about escalation.** Fail-closed release gates intentionally escalate risky diffs (migrations, security, core configs, layouts, boot-loaded classes) to a full run. Position it honestly as *"fast when a change is genuinely scoped, automatically full-run when it isn't"* rather than promising *"80% faster on every PR."*
4. **Ship public proof alongside v0.1 / v1.0.** Modern TIA adopters expect empirical numbers. The repository must include reproducible sample Spring Boot and Grails apps plus an automated mutation-kill harness and historical-replay runner whose results are published in the README.
5. **Keep the compatibility matrix crisp.** Target `Java 21+`, `Gradle 9+` (optional `8.14+` on Java 21), `JUnit Platform / Spock 2.4+`, `Spring Boot 3.4+/4.x`, and `Grails 8+` so maintenance stays sustainable.
