# Contributing to Triumph Test Gate

Read [AGENTS.md](AGENTS.md), [the contracts](docs/CONTRACTS.md), [the architecture](docs/ARCHITECTURE.md), and the [Code of Conduct](CODE_OF_CONDUCT.md) before you propose a change. Where documents differ, the contracts win.

## Prerequisites

- Git, and a JDK that can run the checked-in Gradle wrapper. Sources compile with a Java 21 toolchain, which Gradle downloads if necessary.
- PowerShell 7 for the repository checks.
- Node.js only for the documentation site.

## Propose a Change

1. Search existing issues. Report security issues through [SECURITY.md](SECURITY.md), never in public.
2. Open an issue before a larger feature or a change to an escalation rule, so that the contract and the necessary proof are clear.
3. Create a branch from `0.1.x`. Keep the change focused.
4. Add a test that fails before the change and passes after it. Update the docs if behavior changes.
5. Open a pull request against `0.1.x` with the exact checks that you ran and anything that you could not verify.

Contributions are provided under the [Apache License 2.0](LICENSE).

## Build and Test

On Windows, use `.\gradlew.bat` in place of `./gradlew`.

```bash
./gradlew :test-gate-core:check
./gradlew check
./gradlew :test-gate-fixtures:proveMutations -Plane=grails8 -Papp=spring-boot-app
pwsh ./.github/scripts/check-dashes.ps1
```

The lanes are `grails8` and `grails9`, the proof applications `spring-boot-app` and `grails-app`. Fixtures are standalone builds that resolve the plugins from `build/test-maven-repo`.

Build the documentation from the repository root and open `build/site/index.html`:

```bash
npm install --no-save --no-package-lock --ignore-scripts @antora/cli@3.1.9 @antora/site-generator@3.1.9 @antora/lunr-extension@1.0.0-alpha.13
npx antora --fetch --log-failure-level=warn antora-playbook.yml
```

Antora reads the committed files of the checked-out branch in a linked worktree, and the working tree otherwise.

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

Follow the neighboring code. Published code is Java, with four spaces, and compiler warnings are errors. Use regular hyphens, never em or en dashes. Put a blank line around every Markdown block. Use synthetic names in fixtures and examples: no private domains, hosts, or code.
