# Contributing to Triumph Test Gate

Read [AGENTS.md](AGENTS.md), [the contracts](docs/CONTRACTS.md), [the architecture](docs/ARCHITECTURE.md), and the [Code of Conduct](CODE_OF_CONDUCT.md) before you propose a change. Where documents differ, the contracts win.

## Prerequisites

- Git, and a JDK that can run the checked-in Gradle wrapper. Sources compile with a Java 21 toolchain, which Gradle downloads if necessary.
- Nothing else for the documentation site: Gradle downloads the Node.js version that Antora needs.

## Propose a Change

1. Search existing issues. Report security issues through [SECURITY.md](SECURITY.md), never in public.
2. Open an issue before a larger feature or a change to an escalation rule, so that the contract and the necessary proof are clear.
3. Create a branch from `1.0.x`. Keep the change focused.
4. Add a test that fails before the change and passes after it. Update the docs if behavior changes.
5. Open a pull request against `1.0.x` with the exact checks that you ran and anything that you could not verify.

Contributions are provided under the [Apache License 2.0](LICENSE).

## Build and Test

On Windows, use `.\gradlew.bat` in place of `./gradlew`.

```bash
./gradlew :test-gate-core:check
./gradlew check
./gradlew checkRepo
./gradlew :test-gate-fixtures:proveMutations -Plane=grails8 -Papp=spring-boot-app
```

`check` runs all module tests, `checkPublications`, and `checkRepo` (`checkDashes`, `checkLanguages`, and the `build-logic` check tests) on Java 21; `-PtestJavaVersion=25` selects Java 25. CI runs both, and the proof for every lane and application. Generated mutants run nightly in a workflow of their own.

The lanes are `grails8` and `grails9`, the proof applications `spring-boot-app`, `grails-app`, `spring-boot-projects`, and `grails-projects`. The last two are builds with a library or a Grails plugin, the project with the gate, and a project that nothing uses. Fixtures are standalone builds that resolve the plugins from `build/test-maven-repo`.

`-PcrossCheck=true` also runs all tests after each scoped mutant, and `-Pgenerated=true -Psample=20` uses mutants derived from the main sources. All options are described in `docs-site/modules/ROOT/pages/contributing.adoc`.

Build the documentation with `./gradlew :docs-site:antora` and open `build/site/index.html`. The build fails on a cross reference to a page that does not exist. The site is not part of `check`. In a linked worktree, check out a local branch first. Antora then reads the last commit of the branch, not uncommitted changes.

User documentation states what the code does. Check each option, message, and command against the source, run each example, and copy output from a real run.

## Review Bar

- Anything uncertain escalates to a full run. A change that narrows a rule needs a test for each case that still has to escalate.
- Test with real inputs: compiled classes, real Git repositories, real Spring contexts. Don't mock our own types.
- A missed test is the worst kind of bug. Its fix needs a mutant or a fixture that shows the miss.
- Production configurations and archives stay identical with and without the plugin.
- Don't hide failures behind skips or weaker assertions.
- Never claim more than what a test in this repository proves. Performance numbers need the commit, the machine, and the command.

## AI-Assisted Contributions

AI tools are welcome under the same bar. Disclose them in the pull request, read and understand every changed line, and never report results of checks that you didn't run.

## Style

Follow the neighboring code. Published code is Java, tests and fixtures are Java or Groovy, and builds use the Groovy DSL. Use four spaces. Compiler warnings are errors. Use regular hyphens, never em or en dashes. Put a blank line around every Markdown block. Use synthetic names in fixtures and examples: no private domains, hosts, or code.
