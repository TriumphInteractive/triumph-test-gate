# Security Policy

## Supported Versions

There is no release yet. After the first release, security fixes target the latest release of the `1.0.x` line.

## Report a Vulnerability Privately

Use [GitHub private vulnerability reporting](https://github.com/TriumphInteractive/triumph-test-gate/security/advisories/new). Don't disclose vulnerabilities, exploit details, private source, or credentials in a public issue or pull request.

Include the affected version, a minimal reproduction, expected and observed behavior, and the impact. A way to get a passing receipt for sources that were not tested, without write access to the baseline or the key, is a vulnerability.

## Threat Model

Triumph Test Gate protects against mistakes: stale or mixed-up files, an incomplete recording, a filter that matched nothing, and reports of an earlier run. It warns about edits of existing tests, but it cannot tell whether a test was weakened. It is not a sandbox. The build script, the plugins, and the tests are code that runs with the rights of the build.

### What the Seal Proves

| | SHA-256 seal (always) | HMAC (optional) |
| --- | --- | --- |
| Accidental corruption, or files of two different recordings | Detected | Detected |
| Edits by somebody who can write the files but does not have the key | **Not detected**: the seal can be computed again | Detected |
| Edits by code that runs in a build with the key | Not detected | **Not detected**: that code can read the key and seal anything |
| That the tests are good, or that the code is correct | Not proved | Not proved |

The plain seal is a checksum, not a signature. The HMAC uses one shared key, so everybody who can check it can also create it. It does not identify a person and is no substitute for signed releases or build provenance.

A receipt contains the digest of the change set that was tested. A step that takes a receipt as evidence must check it, and a green build is not enough: a build in which the tasks of the gate are all disabled is green without a receipt. The task `testGateCheckReceipt` checks the seal, the plan that the receipt names, and its `type`, `outcome`, `commitSha`, `dirty`, `mode`, and project, and with `--require-hmac` it accepts only a receipt that is sealed with the key: see [receipts in CI](docs-site/modules/ROOT/pages/ci-setup.adoc#receipts). The check can't tell which job wrote the receipt: an older receipt and its plan for the same commit pass too. A gate build deletes the old receipt as soon as its own code starts. One is left if Gradle refuses the call before that, for example for a wrong option or a broken settings file, or if a job restores old files. So check the receipt only after the gate succeeded in the same job, start from a fresh checkout, and never restore `build/test-gate` from a cache. The gate checks the seal of the baseline in every plan.

### Key Handling

- The key is read only from the environment variable `TEST_GATE_SEAL_KEY`. Never put it on a command line, into a Gradle property, a build script, or a file in the repository.
- Use a random key of at least 32 bytes, for example from `openssl rand -hex 32`. Use one key per repository.
- Expose it only to the step that needs it, as a protected secret of a CI environment.
- Test code and Gradle plugins in that step can read the variable. Give the key only to builds of code that has been reviewed.
- To replace the key, change the secret and record a new baseline. Files that were sealed with the old key are then invalid, and the gate runs everything until there is a new baseline.

### Forks and Untrusted Pull Requests

- Never give the key to a workflow that builds code from a fork or an unreviewed pull request. On GitHub, use `pull_request`, not `pull_request_target`, and don't check out untrusted code in a `workflow_run` job that has secrets.
- Such a workflow must not be able to write baselines, the kill-switch, or its audit log. Give it read-only access to the storage and `contents: read`.
- Don't take a receipt from it as evidence for a release. Its own code could have written that receipt. Record the baseline and run the authoritative gate on reviewed code in a protected branch.
- Without the key, a baseline with an HMAC counts as unsealed, so the gate runs everything. That is the right default for untrusted code. The reverse holds too: a build with the key does not accept a baseline with a plain seal.
- Protect build scripts, workflows, and committed `.test-gate/` files with code owners. A changed build file requires all tests, but only a reviewer can see that somebody removed the gate.

### File Contents

`graph.json`, `coverage.json`, `selection.json`, `receipt.json`, and `killswitch.json` contain class, method, test, and file names and the toolchain. They contain no source code, but treat them as internal if your names are. The Markdown report `summary.md` has names of test tasks, test classes, and files, short commit ids, and the messages of the escalations.

Some contain values as clear text: `coverage.json` in the baseline and the working files below `build/` have the value of every `junit.*` option and of every system property in `testGate.comparedSystemProperties`. If a value differs from the baseline, `selection.json` shows both, and the build log and escalation messages in `summary.md` may expose them too. Never name a property that has a secret, and look at these files before you share them, cache them, or attach them to an issue. [Files and receipts](docs-site/modules/ROOT/pages/files.adoc) describes them.

The tool itself sends nothing to any service. On GitHub Actions, it appends the text of `summary.md` to the file that `GITHUB_STEP_SUMMARY` names, and GitHub publishes that file as the job summary of the workflow run. Everybody who can see the run can read it, which for a public repository is everybody.
