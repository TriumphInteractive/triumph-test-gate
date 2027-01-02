# Market Landscape

Tools that select tests for JVM projects, checked against public sources on **2026-12-24**. Each row describes what the tool says about itself on the linked pages. We have not benchmarked any of them. Check again before you quote a row.

## 1. Summary

- Test selection for Gradle is not an empty field. Several open-source plugins that select tests from coverage or bytecode appeared or were very active in 2026.
- Falling back to a full run when uncertain is common among them, so it is no distinguishing feature by itself.
- None of the tools below documents all of the following together: attribution of a shared Spring context while recording, a graph of server-side views and routes, and a gate that checks the executed inventory against a sealed plan. That combination is what Triumph Test Gate is built for. The full check matrix (Linux and Windows, Java 21 and 25), all eight hand-written fixture mutation catalogs, both kill-switch drills, and all 16 generated-mutant shards passed in hosted CI at commit `adb1f9f` ([Verification run 53221649348](https://github.com/TriumphInteractive/triumph-test-gate/actions/runs/53221649348), [Generated mutants run 53235548468](https://github.com/TriumphInteractive/triumph-test-gate/actions/runs/53235548468)). Cross-checked catalogs and build-time measurements ran locally at commit `24e9c9b`, with no escaped mutant: see the [proof report](PROOF-REPORT.md) for the method and the limits.

## 2. Open Source: Test Selection

| Tool | Latest version, activity | How it selects | Support and stated limits | Source |
| --- | --- | --- | --- | --- |
| **yoriwake** (Apache-2.0) | `0.12.0`, 2026-12-24, very active | JaCoCo coverage per test, plus what the test JVM loaded and read | Gradle 8.14+ and Maven 3.9+, Java 21+ for the build, JUnit Jupiter 5 and 6, Spock, vintage. In a shared JVM, by default most tests run after a typical edit; its remedy is one JVM per class while recording, at 5.44 times the recording time (or 1.66 times with a budget). An edited resource runs everything. It advises against its optimistic mode as the last check before a merge or release, and recommends a full run after merge or nightly | [README](https://github.com/zeuspizza/yoriwake), [reference](https://github.com/zeuspizza/yoriwake/blob/main/docs/reference.md) |
| **SAP Smart Test Picker** (Apache-2.0) | `0.3.0` on GitHub, 2026-12-23, active | Coverage per test from its own ASM agent (default) or JaCoCo, joined from planned shards | Gradle 8.0 to 9.x, Maven 3.9, Java 17+, JUnit Platform. "In-JVM parallel tests and shared cached web contexts are not generally supported." Several explicit steps: inventory, assignment, mapping, join | [README](https://github.com/SAP/smart-test-picker), [compatibility](https://github.com/SAP/smart-test-picker/blob/main/docs/compatibility.md) |
| **Tia** (Apache-2.0) | `0.1.18` release on 2026-07-01, `0.1.19` on Maven Central, repository active | JaCoCo coverage per test class, plus static rules from paths to tests | Gradle 6.1+ with gaps, Maven, JUnit 5 and 6, Spock, Git and Perforce. One JVM and sequential execution while mapping. Its Gradle tasks are not compatible with the configuration cache | [README](https://github.com/mtgleeson/tiatesting) |
| **Blastradius** (Apache-2.0) | `0.4.1`, 2026-12-09, new project | Agent records loaded classes per test, plus one or two static calls | Gradle and Maven, JDK 21+, JUnit 5, Java and Kotlin sources. "Sound by default, not by absolute guarantee"; recommends a daily full run. A non-source change runs everything | [README](https://gitlab.com/khangbao/blastradius) |
| **Affected Tests** (Apache-2.0) | `2.2.41`, 2026-12-01, active | Static source analysis: naming, usage, reverse dependencies. No recording | Gradle 9, Java 21+, JUnit 5. Java and Kotlin; Groovy and Scala files are not mapped and run everything by default. A changed `@Configuration` class or YAML file runs everything by default | [README](https://github.com/vedanthvdev/affected-tests), [limits](https://vedanthvdev.github.io/affected-tests/docs/how-it-works/) |
| **TestImpact** (Apache-2.0) | `0.2.0`, 2026-12-08, new project | Static bytecode dependencies | Gradle 9+, JDK 17+. Recommends the full suite on the main branch and before a release | [README](https://github.com/Aquatic-gg/TestImpact) |

## 3. Open Source: Related Approaches

| Tool | Status | Relation | Source |
| --- | --- | --- | --- |
| **Spring Modulith** | `2.2.0`, 2026-11-19, maintained | JUnit extension since 1.3 that skips tests of unaffected application modules. Granularity is the module. A changed class path resource or build file runs everything | [reference](https://docs.spring.io/spring-modulith/reference/testing.html) |
| **Spring Test Smart Context** | `v1.5`, 2026-12-23, maintained | Orders test classes and closes Spring contexts early. No selection, so it is complementary | [repository](https://github.com/seregamorph/spring-test-smart-context) |
| **AffectedModuleDetector** (Flo Health fork) | `0.7.0`, 2026-11-18, maintained | Selects Gradle modules, not tests. The Dropbox original is archived | [fork](https://github.com/flo-health/AffectedModuleDetector), [original](https://github.com/dropbox/AffectedModuleDetector) |
| **bazel-diff**, **buck2-change-detector** | Maintained | Selects build targets of Bazel and Buck2 | [bazel-diff](https://github.com/Tinder/bazel-diff), [buck2-change-detector](https://github.com/facebookincubator/buck2-change-detector) |
| **Skippy** | Archived; last release `0.0.25`, 2024-12-03 | JaCoCo coverage per test class for Gradle and Maven | [repository](https://github.com/skippy-io/skippy) |
| **STARTS**, **Ekstazi** | Research tools; last Maven plugin releases 2023-01 (`1.4`) and 2018-03 (`5.3.0`) | Static and dynamic selection for Maven. STARTS documents Java 8 to 15 | [STARTS](https://github.com/TestingResearchIllinois/starts), [Ekstazi](https://github.com/gliga/ekstazi) |

[OpenClover](https://github.com/openclover/clover) is maintained (`5.1.1`). Its repository names integrations for Ant, Eclipse, and IDEA and none for Gradle, so it is not listed.

## 4. Commercial

Prices are list prices without discounts, and only where a public page shows them.

| Product | Approach and stated limits | Hosting and price | Source |
| --- | --- | --- | --- |
| **Develocity Predictive Test Selection** | A model predicts which tests give useful feedback, "calibrated to catch over 99% of non-flaky" test task failures. No prediction with fewer than 14 days of data. Recommends to run the remaining tests in a later stage. Supports Spock | Needs a Develocity server and an extra extension. No public price | [manual](https://docs.develocity.ai/predictive-test-selection/) |
| **CloudBees Smart Tests** (formerly Launchable) | Language models rank tests by similarity to the change, without coverage. Recommends a full run later and every night | Hosted. On AWS Marketplace, for 12 months: $120 per Git committer, or $15,000 per test suite | [use cases](https://docs.cloudbees.com/docs/cloudbees-smart-tests/latest/features/predictive-test-selection/use-cases-for-predictive-test-selection), [price](https://aws.amazon.com/marketplace/pp/prodview-mi3tgu7krlo5a) |
| **Teamscale** | Coverage per test. Its Maven integration does not support parallel tests. Changed resource or configuration files don't make a test impacted; recommends regular full runs | Starter, hosted only: 39 EUR per contributor and month. Enterprise, hosted or on-premises: 115 EUR. Billed annually. We could not confirm which plans include test impact analysis | [limits](https://docs.teamscale.com/howto/providing-testwise-coverage/), [price](https://teamscale.com/pricing) |
| **Datadog Test Impact Analysis** | Skips tests whose covered and tracked files did not change. By default it does not detect changes of library dependencies, compiler options, external services, or data files. JUnit, Spock, TestNG, and others | Hosted. Test Optimization per committer and month: $20 (annual), $24 (monthly), $29 (on demand) | [limits](https://docs.datadoghq.com/tests/test_impact_analysis/), [price](https://www.datadoghq.com/pricing/list/) |
| **Tricentis SeaLights** | Coverage-based recommendations. Conservative runs all affected tests, Moderate (its recommended default) about 80% of them, Aggressive about 60%. Recommends periodic full runs | No public price | [strategies](https://docs.sealights.io/knowledgebase/whats-new/april-2026/set-your-test-optimization-strategy), [full runs](https://sealights-docs.tricentis.com/test-optimization/test-optimization-strategy/enabling-test-optimization) |
| **Parasoft Jtest** | Coverage-based selection against a baseline build, in the IDE and in CI. Has a Gradle task | No public price | [product page](https://www.parasoft.com/products/parasoft-jtest/java-test-impact-analysis/) |

## 5. Positioning Rules

1. Never call Triumph Test Gate the first or only open-source tool of its kind. Name yoriwake and SAP Smart Test Picker when somebody asks for alternatives.
2. Lead with what differs: shared Spring contexts while recording, views and routes in the graph, and a gate that verifies what ran.
3. Say plainly that risky changes escalate on purpose. Promise no average saving.
4. Publish numbers only with their method, commit, and machine, from fixtures that others can run.
5. Do not repeat a competitor's measured numbers as a comparison with ours. Each tool measures on its own projects.
