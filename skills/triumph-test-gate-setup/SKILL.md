---
name: triumph-test-gate-setup
description: Set up Triumph Test Gate in a Gradle 9 build of a Java, Groovy, Spring Boot 4.1/4.2, or Grails 8/9 project, record a baseline, run the gate in shadow mode, and diagnose escalations to a full test run.
license: Apache-2.0
---

# Triumph Test Gate Setup

Use this skill to add [Triumph Test Gate](https://github.com/TriumphInteractive/triumph-test-gate) to a Gradle project, or to find out why it runs all tests.

**Status:** stable release `1.0.0` is not published yet, so the release version in step 1 does not resolve. Until the release (or when testing unreleased snapshot fixes), use `1.0.0-SNAPSHOT` from Maven Central Snapshots:

1. In `settings.gradle`, add the Maven Central Snapshots repository to `pluginManagement.repositories`, next to `gradlePluginPortal()`:

   ```groovy
   maven {
       url = 'https://central.sonatype.com/repository/maven-snapshots/'
       mavenContent { snapshotsOnly() }
   }
   ```

2. Add the same `maven { ... }` repository to `repositories` in `build.gradle` (or `dependencyResolutionManagement.repositories` in `settings.gradle`), next to `mavenCentral()`.
3. Use the version `1.0.0-SNAPSHOT`. Pass `--refresh-dependencies` to pick up a newer snapshot.

If you are testing a local source checkout instead of Maven Central Snapshots, run `./gradlew publishToTestMavenRepo` in that checkout and point both repositories at `file:///<checkout>/build/test-maven-repo` (on Windows: `file:///C:/work/triumph-test-gate/build/test-maven-repo`). Tell the user that a local file repository works only on that machine. Stop if the plugin still doesn't resolve.

## Requirements

- Gradle 9.x that itself runs on Java 21 or 25. Java 25 needs Gradle 9.1 or later. Don't upgrade either without being asked.
- Tests on the JUnit Platform: JUnit Jupiter or Spock, with `useJUnitPlatform()` on every `Test` task. Name the tasks in `testGate.testTasks` if some can't use it.
- Spring Boot 4.1 or 4.2, or Grails 8 or 9, if an adapter is used. Spring Boot 3 and Grails 7 are not supported.
- The `git` command on the `PATH`, a Git checkout that contains the commit of the baseline, and a `.gitignore` with `.gradle/` and `build/`.

## Step 1: Apply the Plugin

Apply it to the Gradle project that contains the tests. One gate covers one project.

```groovy
plugins {
    id 'com.triumphinteractive.test-gate' version '1.0.0'
    // Spring Boot:
    id 'com.triumphinteractive.test-gate.spring-boot' version '1.0.0'
    // Grails, instead of the line above:
    // id 'com.triumphinteractive.test-gate.grails' version '1.0.0'
}
```

- Make sure that the project has `mavenCentral()` in `repositories`.
- Don't add `com.triumphinteractive.testgate:*` dependencies yourself.
- Don't change `forkEvery`. Shared Spring contexts are supported.
- Add no `mode` line. The mode is the Gradle property `testGateMode`: `-PtestGateMode=shadow`, `preflight`, or `authoritative`, which is the default. A build file that sets another mode than the property fails the build.
- Every edit of a build file means full runs until the next baseline, so make all build changes before the recording.
- If the project has `gradle/verification-metadata.xml`, Gradle refuses the plugin until its checksums are there (`Dependency verification failed`). The plugin, its engine, its adapters, its recorder, and their libraries all need an entry. Once the plugin is in the build file, let Gradle add them:

  ```bash
  ./gradlew --write-verification-metadata sha256 testGatePlan
  git diff gradle/verification-metadata.xml
  ```

  This trusts whatever the repositories deliver right now, so go through the diff with the user before the commit: only components of `com.triumphinteractive` and libraries that they bring should be new, each from a repository that the user trusts, and no old checksum should be gone. If the file has `<verify-signatures>true</verify-signatures>`, use `pgp,sha256` in the place of `sha256`. Do this again after an update of the plugin. Never turn verification off, not with `--dependency-verification off` or `lenient` and not in the file, and add no `trusted-artifacts` entry for the plugin.

## Step 2: Check the Build and the Tests

1. Parallel execution within a JVM must be off while recording. The recording turns it off for JUnit Jupiter itself. For Spock, `runner.parallel` must be off. `maxParallelForks` can stay.
2. Every task of `testGate.testTasks` takes part in every gate run. Look for `enabled = false`, `onlyIf`, and `-x` on such tasks, and on compile and resource tasks: they fail the gate. Take a test task that should not take part out of `testTasks`, and tell the user that the gate then never asks for its tests: something else has to run them.
3. Look for `junit.*` options. The gate must know them when it plans. `systemProperty` on the task is fine. A `jvmArgumentProviders` entry or an `environment` value of the task that sets one fails the build. If another system property of the test tasks decides what the tests do, such as `spring.profiles.active`, suggest `testGate.comparedSystemProperties = ['spring.profiles.active']`. Its value is stored as clear text, so never name a property with a secret.
4. Look for tests that read repository files with their own code (`Files.walk`, `new File('src/...')`). Declare every one of them:

   ```groovy
   testGate {
       policy {
           sourceReadingTests = ['com.example.LicenseHeaderSpec': ['src/main/java/**']]
       }
   }
   ```

   Tests that read compiled classes with ArchUnit, ClassGraph, Reflections, Spring's class path scanner, ASM, or a similar library need no entry.
5. A file that the gate knows nothing about, for example test data, requires all tests when it changes. That is the safe result, so leave it. Suggest `policy.ignored` only for a single known file, only if no production code reads it and every test that reads it is declared, and let the user decide. Never ignore a whole directory such as `.github/**`.
6. A file below a source or resource directory counts even if Git ignores it. If the build writes such a file with other bytes each time, every run is a full run, and the message has `The checked-out commit does not contain this path`. First make the content the same in every build, or write the part that changes only in the release build. An entry in `policy.ignored` makes the gate blind for the file and also turns off the built-in rules for it. Suggest one only for exactly that path, if no production code depends on what changes and every test that reads the file is in `sourceReadingTests`. Ask the user before you change `policy.ignored`. If you are not sure, keep the full run. The build time in Spring Boot's `build-info.properties` needs no entry. A local settings file belongs outside the source directories.
7. A change of a `*.md` or `*.adoc` file affects no test by default. Two exceptions: the file is below a source or resource directory, or a test class has its name in a string, which selects that test. If Markdown files of the project are normative, for example a specification that the tests have to follow, add them to `policy.alwaysFullRun`, so that a change of them runs everything: `testGate { policy { alwaysFullRun { paths 'docs/spec/**/*.md' } } }`.
8. A test task with `testClassesDirs = files(...)` must say which task compiles the classes: use `sourceSets.<name>.output.classesDirs`, or `files(...).builtBy(<task>)`. The gate also finds a task of the same build that the test task depends on, if that task declares its outputs. `Note: :it has no class file, so it has no tests.` is right only for a task that is meant to be empty.
9. Suggest a few fast end-to-end tests as `policy.canaries`, but let the user decide.

## Step 3: Record a Baseline

Ask before you commit. The checkout must be clean and must contain the build file with the plugin, or the recording can't become a baseline.

```bash
./gradlew testGateMergeCoverage -PtestGateCollect=true
```

If it fails, read the reason: a failed test, parallel test classes, a class that could not be recorded, or a reactive result that `the recorder cannot follow`. For the last one, `policy.perCallCallbacks` helps only if the library asks the method each time and keeps nothing. Check that in the library, and let the user decide. Fix the cause. Never edit the JSON files.

A baseline narrows runs only with the operating system, architecture, Gradle version, and plugin version of the recording, and with the same Java for the tests, by exact version and vendor. Record it where the gate will run. On another system, record another one.

Decide with the user whether `.test-gate/baseline/` is committed or ignored by Git. Don't ignore `.test-gate/killswitch.json`.

## Step 4: Run the Gate

```bash
./gradlew testGateVerify -PtestGateMode=shadow
```

The output has `SCOPED: <n> of <m> test classes`, or `FULL: <CODE>: <message>` with up to four `also:` lines. In shadow mode `SHADOW_MODE` is one of the reasons, but others can stand before it: check that `mode` is `shadow` in `build/test-gate/selection.json`. The line `The selector alone would have chosen ...` shows what a scoped run would do. It is there only if the change itself allows one. `selection.json` has everything: `mode`, `decision`, `naturalDecision`, `escalations`, `wouldSelect`, `testReasons`, `ignoredChanges`.

- `build/test-gate/summary.md` has the result as a short Markdown report. On GitHub Actions, the gate also appends it to `$GITHUB_STEP_SUMMARY`, so everybody who can see the workflow run can read it: names of classes and files, and values of compared system properties that differ from the baseline. Use it for people, and `selection.json` or the receipt for decisions.
- To see a scoped run, use `-PtestGateMode=preflight`. To see only the plan, without running tests, run `./gradlew testGatePlan` alone. It is not needed before `testGateVerify`, which makes its own plan.
- After a shadow run, the line `Shadow check` says whether the selection would have missed a failed test.
- Don't use `--tests` with the gate, and don't exclude a task that it needs with `-x`. The build fails then.
- A plain `./gradlew test` is not gated.
- For a release, don't read the receipt yourself. Run `./gradlew testGateCheckReceipt --commit <full commit id> --accept-mode authoritative`, and add `--require-hmac` if the job has `TEST_GATE_SEAL_KEY`. It fails unless `build/test-gate/receipt.json` is a passed run of that commit in that mode, with every test task of the build. It can't tell which job wrote the receipt, so run it only after the gate succeeded in the same job, on a fresh checkout, and never restore `build/test-gate` from a cache.

If the selected tests take too long for one build, the gate can run in parts, each in its own checkout of the commit: `testGateStartParts`, then `testGateRunPart` for each part, then `testGateVerifyParts`, which writes the receipt. Rules for a script that does this:

- Give each run a new directory (`-PtestGateRun`), outside of the checkout or ignored by Git, and keep the id that `testGateStartParts` prints for `-PtestGateRunId`.
- Give the start and the last step the same mode. Give each class of `tests` in `plan.json` to exactly one part.
- Never delete the file of a failed or broken try, and copy all of them back from other machines.

## Step 5: Diagnose

The code after `FULL:` is the reason. The escalations page of the documentation has one entry for each code, with what to do.

```bash
./gradlew testGateExplain --file <path from the repository root> --test <test class>
```

| Code | First thing to check |
| --- | --- |
| `BASELINE_*` | Are all three files there, is the baseline commit in the clone (`fetch-depth: 0`), and does the run have the seal key of the recording? |
| `TOOLCHAIN_MISMATCH` | Same operating system, architecture, Gradle version, and plugin version as the recording? |
| `TEST_DISCOVERY_CHANGED` | The message names the setting: a filter, a `junit.*` option, or the Java of the test task, by exact version and vendor. Use the same in both runs |
| `TEST_CLASSPATH_CHANGED` | The message names the entry. Use fixed library versions. An entry such as `app.jar!META-INF/MANIFEST.MF` is a value in the jar of the project that changes with every build |
| `NEW_TEST_TASK`, `TEST_TASK_MISSING`, `UNMAPPED_TEST` | Did the test tasks or `testTasks` change? Record a new baseline |
| `UNANALYZABLE_FILE` | The message says why, for example a template that can't be parsed or that no class names |
| `FORCED`, `SHADOW_MODE` | Requested by `-PtestGateForceFull=true` or `-PtestGateMode=shadow` |
| `POLICY_PATH`, `BOOT_*`, `FRAMEWORK_CLASS_CHANGED`, `DISCOVERABLE_CLASS`, `INITIALIZER_CHANGED`, `MODULE_CHANGED` | Intended. If the change was merged long ago, the baseline is old: record a new one |
| `UNMAPPED_FILE` | The gate knows nothing about the file, and a full run is the safe result. See items 5 and 6 of step 2. Ask before you change `policy.ignored` |
| `TEST_WEAKENED` | Only with `enforceAppendOnlyTestEdits = true`: an existing test was edited in a way that can remove or change a test, or its file moved. Without the option the gate prints a warning. In both cases a person should review the edit |
| `KILLSWITCH_ACTIVE` | A selection missed a failing test. `.test-gate/killswitch.json` names it. Find the cause before anybody clears it |

If the gate fails, the lines below `The test gate failed (verify):` start with a code such as `TEST_FAILED`, `FEWER_TESTS`, or `NEW_SKIP`. `FEWER_TESTS` and `NEW_SKIP` mean that a test of the baseline is missing without an edit that explains it, or skipped now. No mode and no full run accepts that. Restore the test. Only if the user wants the loss and has reviewed it, record a new baseline with the change. `TEST_OWNERS` stops the check before it writes a receipt: keep the log, and run again, one build at a time. A new test that is disabled passes with a `Note:`. `Configuration error (<option>): ...` names the setting to correct. The troubleshooting page of the documentation explains each code.

## Rules

- Never disable rules, ignore files, add `perCallCallbacks`, or set `requireSealed = false` only to get fewer full runs. Explain the trade-off and let the user decide.
- Never disable, skip, or delete a test to make the gate green.
- Never clear or delete the kill-switch without a confirmed cause.
- Never write `TEST_GATE_SEAL_KEY` into a file, a build script, or a command line. Never expose it to jobs that build forks or unreviewed pull requests.
- Recommend leaving shadow mode only after scoped plans have left tests out on real changes, a test that was broken on purpose was selected, and the kill-switch path was tried. Many green shadow runs alone prove little. Keep regular full runs.

Report the versions, the decision, the escalation codes, and what you could not verify.
