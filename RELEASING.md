# Releasing Triumph Test Gate

This is the maintainer procedure. Nothing has been released yet, and the accounts, environments, and secrets below don't exist yet. `build` publishes nothing.

All five modules (`test-gate-core`, `test-gate-runtime`, `test-gate-spring-boot`, `test-gate-grails`, `test-gate-gradle-plugin`) and the three plugin markers share the version in `gradle.properties`.

## Checklist

1. Check for new patch releases of every version in [docs/CONTRACTS.md](docs/CONTRACTS.md), section 1, and update the fixture lanes.
2. Set `version` in `gradle.properties` to a version without `-SNAPSHOT`. Finalize `CHANGELOG.md`, and list in `COMPATIBILITY.md` only combinations with a green CI run.
3. Get a green `verification.yml` run on the release commit, including all four mutation proof jobs. Let it finish: a newer push cancels it.
4. Search the repository for private names, hosts, paths, and dependencies.
5. Build locally and inspect the artifacts: `./gradlew build publishAllPublicationsToTestLocalRepository`. `build` runs `checkPublications` on the bundle for Maven Central (`build/nmcp/zip/aggregation.zip`): the five modules and three plugin markers only, each module with sources, Javadoc, and the POM metadata that Central requires, no reference to the fixtures, and no dependency of `test-gate-runtime`. With the signing key in the environment, `./gradlew checkRelease` makes the checks of a release without uploading anything.
6. Run `release.yml` on the release commit. Review the staged deployment in the [Central Portal](https://central.sonatype.com/) and release it there.
7. When all modules resolve from Maven Central, run `publish-plugin.yml` on the same commit. It checks every module and every dependency of the plugin first.
8. Verify new Java, Spring Boot, and Grails projects that use only the Plugin Portal and Maven Central, without `mavenLocal()` or an included build: record a baseline, run a scoped gate, and run an escalated gate.
9. Create the tag `v<version>`, and set the next `-SNAPSHOT` version.

Published versions are immutable. Correct a mistake with a new version.

## Workflows

All publishing workflows start only by hand (`workflow_dispatch`), from `0.1.x` or a `v*` tag; snapshots only from `0.1.x`. Each has a job without secrets that must pass before the publishing job starts.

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
4. Create the three environments under **Settings > Environments** before the first run, because GitHub creates a missing environment without protection. Allow only `0.1.x` and, except for snapshots, `v*`. Require a reviewer for `maven-central` and `gradle-plugin-portal`.
5. Store the secrets only in these environments, never as repository or organization secrets, because any workflow on any branch could read those.
