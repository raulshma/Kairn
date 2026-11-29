# Publishing

This guide is for Kairn maintainers. Consumers should follow [README](../README.md#add-jitpack) for JitPack setup or [README](../README.md#add-github-packages-alternative) for read-only GitHub Packages access.

## Publication coordinates

All nine library modules use:

- Group: `com.raulshma.kairn`
- Version: `0.2.0`
- Repository: `https://maven.pkg.github.com/raulshma/Kairn`
- License in generated POMs: Apache License 2.0

| Project | Artifact ID |
| --- | --- |
| `:kairn-core` | `core` |
| `:kairn-whatsnew` | `whatsnew` |
| `:kairn-http-okhttp` | `http-okhttp` |
| `:kairn-source-github` | `source-github` |
| `:kairn-storage-datastore` | `storage-datastore` |
| `:kairn-android` | `android` |
| `:kairn-noop` | `noop` |
| `:kairn-ui-compose` | `ui-compose` |
| `:kairn-testing` | `testing` |

`app` and build logic are not published. KMP modules publish JVM/Android variants, Gradle module metadata, sources, and Dokka-generated Javadoc. Android modules publish their release AAR variant with sources and Javadoc.

## Build environment

The repository currently uses:

| Tool | Version / requirement |
| --- | --- |
| JDK | 17 |
| Gradle wrapper | 9.9.2 |
| Kotlin | 2.4.21 |
| Android Gradle Plugin | 9.5.3 |
| Android compile SDK | 37 |
| Android minimum SDK | 24 |
| Binary compatibility validator | 0.18.1 |
| Dokka | 2.2.0 |

Use `./gradlew`, install Android SDK 37, and keep local SDK/build caches writable. Publication tasks run Dokka for Javadoc artifacts, so a successful compile alone is not a publication check.

## Pre-publication checks

Run from the repository root:

```bash
./gradlew test
./gradlew check
./gradlew assemble
./gradlew apiCheck
```

For the demo's flavor-specific JVM tests, the relevant tasks are:

```bash
./gradlew :app:testStoreDebugUnitTest :app:testFdroidDebugUnitTest
```

`apiCheck` validates the seven KMP modules with API snapshots. `app`, `kairn-android`, and `kairn-ui-compose` are intentionally ignored by root API validation. Review Android and Compose public source changes manually.

After an intentional public API change, regenerate the tracked snapshots and review the diff before publishing:

```bash
./gradlew apiDump
./gradlew apiCheck
```

Do not update snapshots merely to make an unintended break pass.

## Generate documentation

The root Dokka configuration aggregates all nine library modules. Generate aggregate HTML with:

```bash
./gradlew dokkaGeneratePublicationHtml
```

Publication uses per-publication Dokka Javadoc generation. To inspect one module:

```bash
./gradlew :kairn-core:dokkaGeneratePublicationJavadoc
```

Dokka documents public visibility only. Each publication's Javadoc JAR depends on `dokkaGeneratePublicationJavadoc`. Source links use:

```text
https://github.com/raulshma/Kairn/tree/v<version>/<module>
```

Publish from the matching `v<version>` tag so those links resolve.

## Credentials

Use a GitHub username and a **classic** PAT. Consumer resolution needs `read:packages`; publishing needs `write:packages`.

```bash
export GPR_USER="your-github-username"
export GPR_TOKEN="your-classic-pat-with-write-packages"
```

Never commit tokens or put them in release notes, POMs, source/Javadoc artifacts, or logs. Prefer CI secrets for automated runs.

The publishing plugin resolves credentials in this order:

1. Gradle property `gpr.user` / `gpr.key`
2. Environment variable `GPR_USER` / `GPR_TOKEN`

If using Gradle properties locally, keep them in the user-level `~/.gradle/gradle.properties`, outside the repository, rather than a committed project file.

## Publish to a local Maven repository

No GitHub credentials are required for local publication:

```bash
./gradlew publishToMavenLocal
```

A consumer can resolve the artifacts by adding `mavenLocal()` before other repositories:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenLocal()
        google()
        mavenCentral()
    }
}
```

Local publication is useful for checking coordinates, POMs, source/Javadoc JARs, and a clean consumer build. It does not create GitHub Releases or update GitHub Packages.

## Publish all modules to GitHub Packages

With `GPR_USER` and `GPR_TOKEN` set, run:

```bash
./gradlew publishAllPublicationsToGitHubPackagesRepository
```

The configured repository name is `GitHubPackages`, and its URL comes from `kairnGithubOwner=raulshma` and `kairnGithubRepository=Kairn`. To publish one module while debugging:

```bash
./gradlew :kairn-core:publishKotlinMultiplatformPublicationToGitHubPackagesRepository
./gradlew :kairn-android:publishReleasePublicationToGitHubPackagesRepository
```

KMP publication names are `kotlinMultiplatform`; Android library publication names are `release`. The aggregate task publishes all nine modules and waits for their source/Javadoc artifact dependencies.

After publication, verify that every package is visible to the intended audience:

- Open the repository's GitHub Packages settings.
- Set every published Maven package, including KMP platform artifacts, to public if public consumption is intended.
- Public packages still require consumer credentials; visibility does not make the registry anonymous.
- Confirm version `0.2.0`, POM license/SCM metadata, `.module` metadata, sources, and Javadoc are present.

## 0.2.0 tag and release process

1. Confirm `kairnVersion=0.2.0`, `kairnGroup=com.raulshma.kairn`, owner, and repository in `gradle.properties`.
2. Run tests, `check`, `assemble`, `apiCheck`, and Dokka generation.
3. Review the working tree and commit the intended release changes using the repository's normal review process.
4. Create and push an annotated release tag:

   ```bash
   git tag -a v0.2.0 -m "Kairn 0.2.0"
   git push origin v0.2.0
   ```

5. Check out that exact tag in the publishing environment and publish all modules to GitHub Packages.
6. Create a GitHub Release for `v0.2.0` with the [0.2.0 changelog](../CHANGELOG.md#020---2026-11-29).
7. If the release is also used to distribute a sample/demo APK, attach the APK and correct SHA-256 checksums. Maven library publication and app update assets are separate processes.
8. Resolve all nine root modules and their platform variants from clean consumer projects using a read-only `read:packages` credential.

Dokka source links and release metadata are version-derived. Avoid publishing `0.2.0` from an untagged or different commit if the release is meant to represent tag `v0.2.0`.

## Immutable versions and fixes

Treat a published Maven version as immutable. Do not assume a failed or partial `0.2.0` upload can safely be overwritten or deleted and reuploaded; downstream caches and immutable registry behavior can preserve mixed/missing state.

For any change after `0.2.0` has been consumed:

1. Increment `kairnVersion` to a new version such as `0.2.1`.
2. Run the full checks again.
3. Tag the matching `v0.2.1` commit.
4. Publish the new version and create the matching GitHub Release.
5. Document the change in `CHANGELOG.md`.

If an initial publication is incomplete before broad consumption, verify the registry's current deletion/replacement rules and coordinate cache invalidation explicitly. The safe default is a new version.

## Consumer smoke test

In a separate project, add the GitHub Packages repository with a read-only classic PAT and resolve a JVM and Android coordinate:

```kotlin
dependencies {
    implementation("com.raulshma.kairn:core:0.2.0")
    implementation("com.raulshma.kairn:android:0.2.0")
}
```

Compile a minimal `UpdateKit` setup and an Android manifest merge. This catches missing variants, metadata, AAR/Javadoc artifacts, and permission/receiver packaging problems that maintainer-unit tests may not expose.
