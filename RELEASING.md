# Releasing Triumph Test Gate

This is the maintainer procedure. Stable release `1.0.0` is not published yet; `1.0.0-SNAPSHOT` is published to Maven Central Snapshots. `build` publishes nothing.

All five modules (`test-gate-core`, `test-gate-runtime`, `test-gate-spring-boot`, `test-gate-grails`, `test-gate-gradle-plugin`) and the three plugin markers share the version in `gradle.properties`.

## Checklist

1. Check for new patch releases of every version in [docs/CONTRACTS.md](docs/CONTRACTS.md), section 1, and update the fixture lanes.
2. Set `version` in `gradle.properties` to a version without `-SNAPSHOT`. Finalize `CHANGELOG.md`, and list in `COMPATIBILITY.md` only combinations with a green CI run.
3. For `1.0.0`, remove the wording that nothing is released yet. See [the list of files](#wording-to-remove-for-100).
4. Get a green `verification.yml` run on the release commit, including all eight mutation proof jobs (two lanes with four applications each). Let it finish: a newer push cancels it.
5. Search the repository for private names, hosts, paths, and dependencies.
6. Build locally and inspect the artifacts: `./gradlew build publishAllPublicationsToTestLocalRepository`. `build` runs `checkPublications` on the bundle for Maven Central (`build/nmcp/zip/aggregation.zip`): the five modules and three plugin markers only, each module with sources, Javadoc, and the POM metadata that Central requires, no reference to the fixtures, and no dependency of `test-gate-runtime`. With the signing key in the environment, `./gradlew checkRelease` makes the checks of a release without uploading anything.
7. Run `release.yml` on the release commit. Review the staged deployment in the [Central Portal](https://central.sonatype.com/) and release it there.
8. When all modules resolve from Maven Central, run `publish-plugin.yml` on the same commit. It checks every module and every dependency of the plugin first.
9. Verify new Java, Spring Boot, and Grails projects that use only the Plugin Portal and Maven Central, without `mavenLocal()` or an included build: record a baseline, run a scoped gate, and run an escalated gate.
10. Create the tag `v<version>`, push it as described in [What to Push](#what-to-push), and set the next `-SNAPSHOT` version.

Published versions are immutable. Correct a mistake with a new version.

### Wording to Remove for 1.0.0

These files say that nothing is released, or explain how to work without a release:

- `README.md`: the status line and the comment `// not released yet` in the release setup example (keep the snapshot versions subsection)
- `SECURITY.md`: supported versions
- `CHANGELOG.md`: the heading `Unreleased`, and the sentence that nothing has been released yet
- `RELEASING.md`: the first paragraph, and this section
- `.github/SUPPORT.md`: the first paragraph
- `docs-site/modules/ROOT/pages/index.adoc`: the note at the top
- `docs-site/modules/ROOT/pages/changelog.adoc`: the first sentence
- `docs-site/modules/ROOT/pages/comparison.adoc`: the first item of "What Speaks Against It"
- `docs-site/modules/ROOT/pages/getting-started.adoc`: the "not published yet" wording in "Using Snapshot Versions", and switch the example project from `1.0.0-SNAPSHOT` to `1.0.0` (keep the snapshot versions subsection)
- `skills/triumph-test-gate-setup/SKILL.md`: the "not published yet" status wording (keep snapshot instructions as optional)

Update the verified hosted CI run links in `COMPATIBILITY.md`, `docs-site/modules/ROOT/pages/compatibility.adoc`, `README.md`, `docs-site/modules/ROOT/pages/index.adoc`, and `docs/MARKET-LANDSCAPE.md` to point to the green CI run on the release commit.

## What to Push

Push only the branch `1.0.x` and `v*` tags to the public repository, each by name:

```bash
git push origin 1.0.x
git push origin v<version>
```

Never use `git push --all` or `git push --mirror`. A local clone can have work branches and other refs that are not meant to be public, and `--mirror` also deletes remote refs that the clone does not have.

## Workflows

All publishing workflows start only by hand (`workflow_dispatch`), from `1.0.x` or a `v*` tag; snapshots only from `1.0.x`. Each has a job without secrets that must pass before the publishing job starts.

| Workflow | Version | Environment | Environment secrets |
| --- | --- | --- | --- |
| `publish-snapshot.yml` | Requires `-SNAPSHOT` | `maven-central-snapshots` | `CENTRAL_PORTAL_USERNAME`, `CENTRAL_PORTAL_PASSWORD` |
| `release.yml` | Refuses `-SNAPSHOT` | `maven-central` | The two above, `SIGNING_IN_MEMORY_KEY`, `SIGNING_IN_MEMORY_KEY_PASSWORD` |
| `publish-plugin.yml` | Refuses `-SNAPSHOT` | `gradle-plugin-portal` | `GRADLE_PUBLISH_KEY`, `GRADLE_PUBLISH_SECRET`, `SIGNING_IN_MEMORY_KEY`, `SIGNING_IN_MEMORY_KEY_PASSWORD` |

The upload tasks repeat the checks, so a run by hand has them too. Tasks for Maven Central releases and `publishPlugins` depend on `checkRelease`, which refuses a `-SNAPSHOT` version, a working tree with uncommitted changes, and files without a signature. Tasks for snapshots depend on `checkSnapshot`, which refuses a release version and uncommitted changes. To see the tasks of an upload without running them, add `--dry-run` and any value for `-PcentralPortalUsername` and `-PcentralPortalPassword`.

## Set Up Once

1. Verify the `com.triumphinteractive` namespace in the Central Portal, enable snapshots for it, and create a user token.
2. Create a Gradle Plugin Portal account and API key. The first publication needs manual approval.
3. Create a GPG key and publish its public part on a key server that Central supports.
4. Create the three environments under **Settings > Environments** before the first run, because GitHub creates a missing environment without protection. Allow only `1.0.x` and, except for snapshots, `v*`. Require a reviewer for `maven-central` and `gradle-plugin-portal`.
5. Provide the publishing secrets to these environments (either as environment secrets, or as organization secrets scoped to selected repositories so only approved runs on `1.0.x` / `v*` use them).
6. Enable private vulnerability reporting in the security settings of the GitHub repository. The links in `SECURITY.md` and `.github/SUPPORT.md` need it.
7. Protect the branch `1.0.x`: no force pushes, no deletion, and the jobs of `verification.yml` as required checks.
8. Create the labels `dependencies`, `ci`, and `gradle`, which `.github/dependabot.yml` gives to its pull requests.
