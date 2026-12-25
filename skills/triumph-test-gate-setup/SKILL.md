---
name: triumph-test-gate-setup
description: Set up Triumph Test Gate in a Gradle 9 build of a Java, Groovy, Spring Boot 4.1/4.2, or Grails 8/9 project, record a baseline, run the gate in shadow mode, and diagnose escalations to a full test run.
license: Apache-2.0
---

# Triumph Test Gate Setup

Use this skill to add [Triumph Test Gate](https://github.com/triumphtestgate/triumph-test-gate) to a Gradle project, or to find out why it runs all tests.

**Status:** version `0.1.0` is not released yet. Check that the plugin resolves before you change a build, and stop if it doesn't. A build from source is `0.1.0-SNAPSHOT` in `build/test-maven-repo` of a checkout, after `./gradlew publishToTestMavenRepo` there.

## Requirements

- Gradle 9.x and Java 21 or 25. Don't upgrade either without being asked.
- Tests on the JUnit Platform: JUnit Jupiter or Spock, with `useJUnitPlatform()` on every `Test` task. Name the tasks in `testGate.testTasks` if some can't use it.
- Spring Boot 4.1 or 4.2, or Grails 8 or 9, if an adapter is used. Spring Boot 3 and Grails 7 are not supported.
- The `git` command on the `PATH`, a Git checkout that contains the commit of the baseline, and a `.gitignore` with `.gradle/` and `build/`.

## Step 1: Apply the Plugin

Apply it to the Gradle project that contains the tests. One gate covers one project.

```groovy
plugins {
    id 'com.triumphinteractive.test-gate' version '0.1.0'
    // Spring Boot:
    id 'com.triumphinteractive.test-gate.spring-boot' version '0.1.0'
    // Grails, instead of the line above:
    // id 'com.triumphinteractive.test-gate.grails' version '0.1.0'
}

testGate {
    mode = providers.gradleProperty('testGateMode').orElse('shadow')
}
```

- Make sure that the project has `mavenCentral()` in `repositories`.
- Don't add `com.triumphinteractive.testgate:*` dependencies yourself.
- Don't change `forkEvery`. Shared Spring contexts are supported.
- The mode line makes `shadow` the default and lets a command choose another mode with `-PtestGateMode=preflight` or `-PtestGateMode=authoritative`. Every edit of a build file means full runs until the next baseline, so don't switch modes by editing.

## Step 2: Check the Tests

1. Look for parallel execution within a JVM (`junit.jupiter.execution.parallel.enabled=true`, or Spock's `runner.parallel`). It must be off while recording. `maxParallelForks` can stay.
2. Look for tests that read repository files (`Files.walk`, `new File('src/...')`, architecture tests). Declare them. If the files are not sources or templates, for example test data, they also need an entry in `policy.ignored`, or every change to them is a full run. Ask before you add one:

   ```groovy
   testGate {
       policy {
           sourceReadingTests = ['com.example.ArchitectureSpec': ['src/main/java/**']]
       }
   }
   ```

3. Suggest a few fast end-to-end tests as `policy.canaries`, but let the user decide.

## Step 3: Record a Baseline

Ask before you commit. The checkout must be clean and must contain the build file with the plugin, or the recording can't become a baseline.

```bash
./gradlew testGateMergeCoverage -PtestGateCollect=true
```

If it fails, read the reason: a failed test, parallel test classes, or a class that could not be recorded. Fix the cause. Never edit the JSON files.

Decide with the user whether `.test-gate/baseline/` is committed or ignored by Git. Don't ignore `.test-gate/killswitch.json`.

## Step 4: Run the Gate

```bash
./gradlew testGateVerify
```

The output has `SCOPED:` or `FULL:` with the reason in a sentence. Read `build/test-gate/selection.json` for the codes: `decision`, `naturalDecision`, `escalations`, `wouldSelect`. In shadow mode the decision is always `FULL`. To see a scoped run, add `-PtestGateMode=preflight`.

- Don't use `--tests` with the gate, and don't exclude tasks with `-x`. The gate fails.
- A plain `./gradlew test` is not gated.

## Step 5: Diagnose

```bash
./gradlew testGateExplain --file <path from the repository root> --test <test class>
```

| Code | First thing to check |
| --- | --- |
| `BASELINE_*` | Are all three files there, and is the baseline commit in the clone (`fetch-depth: 0`)? |
| `TOOLCHAIN_MISMATCH` | Same Java runtime, Gradle version, and operating system as the recording? |
| `NEW_TEST_TASK`, `TEST_TASK_MISSING`, `UNMAPPED_TEST` | Did the test tasks or `testTasks` change? Record a new baseline |
| `TEST_DISCOVERY_CHANGED`, `TEST_CLASSPATH_CHANGED` | The message names the setting or the file. Use the same Gradle properties in both runs, and fixed library versions |
| `UNANALYZABLE_FILE` | The message says why, for example a template that can't be parsed or that no class names |
| `FORCED`, `SHADOW_MODE` | Requested by `-PtestGateForceFull=true` or `mode = 'shadow'` |
| `POLICY_PATH`, `BOOT_*`, `FRAMEWORK_CLASS_CHANGED`, `DISCOVERABLE_CLASS`, `INITIALIZER_CHANGED`, `MODULE_CHANGED` | Intended. If the change was merged long ago, the baseline is old: record a new one |
| `UNMAPPED_FILE` | The gate knows nothing about the file. If no test depends on it, ask about `ignored`. If tests read it, it needs `sourceReadingTests` for those tests and `ignored` |
| `TEST_WEAKENED` | An existing test was edited. A full run is correct |
| `KILLSWITCH_ACTIVE` | A selection missed a failing test. `.test-gate/killswitch.json` names it. Find the cause before anybody clears it |

If `testGateVerify` fails, its last lines start with a code such as `TEST_FAILED` or `FEWER_TESTS`. The troubleshooting page of the documentation explains each one.

## Rules

- Never disable rules, ignore files, set `requireSealed = false`, or turn off `enforceAppendOnlyTestEdits` only to get fewer full runs. Explain the trade-off and let the user decide.
- Never clear or delete the kill-switch without a confirmed cause.
- Never write `TEST_GATE_SEAL_KEY` into a file, a build script, or a command line. Never expose it to jobs that build forks or unreviewed pull requests.
- Recommend leaving shadow mode only after real changes have run without a missed failure, and keep regular full runs.

Report the versions, the decision, the escalation codes, and what you could not verify.
