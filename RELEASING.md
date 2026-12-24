# Releasing

The library is published to Maven Central as `com.fishaudio.agent:agent-android-core`. Versions here are this SDK's own; they do not follow the JavaScript packages.

Maven Central cannot take a release back. Fix forward with a new version.

## Once, before the first release

- **A Central Portal account** at [central.sonatype.com](https://central.sonatype.com), registered with a shared company address so the namespace does not belong to one person.
- **The namespace.** `com.fishaudio` has to be verified in the portal: add the namespace there and put the TXT record it shows on `fishaudio.com`. Whoever manages that domain's DNS has to do this once. The group and the Kotlin package (`com.fishaudio.agent`) follow from it and stay as they are.
- **A signing key.** Maven Central requires GPG signatures, and the public key has to be on a public keyserver.
- **The `maven-central` environment** (Settings → Environments), which the release workflow runs in. A repository admin sets it up:
  - **Required reviewers:** who has to approve a release before it runs.
  - **Deployment branches and tags:** selected tags only, with the pattern `[0-9]*.[0-9]*.[0-9]*`, so that nothing but a version tag can use the environment.
  - **Environment secrets**, kept here and not as repository secrets, so that no other workflow can read them:

  | Secret | Value |
  |---|---|
  | `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` | A user token generated in the portal (not the login) |
  | `SIGNING_KEY` | The private key, in the form the [publish plugin](https://vanniktech.github.io/gradle-maven-publish-plugin/central/) describes for `signingInMemoryKey` |
  | `SIGNING_KEY_PASSWORD` | The key's passphrase |
- **A tag ruleset** (Settings → Rules → Rulesets) on tags that match `[0-9]*.[0-9]*.[0-9]*`: creating, updating and deleting them is restricted to the people who release.

## A release

1. Set `VERSION_NAME` in `gradle.properties`. Set the same version in `README.md` and `docs/android.md`: in the install snippets, and in the links to the docs at the release's tag. Set it in the example app's dependency too, in `example/app/build.gradle.kts`. A test fails while one of them names another version. In `CHANGELOG.md`, move what is under *Unreleased* into a section for the version.
2. Merge to `main`, then tag that commit with the plain version and push the tag:

   ```sh
   git tag 0.1.0 && git push origin 0.1.0
   ```

The `Release` workflow waits for a reviewer of the `maven-central` environment to approve it. It then checks that the tagged commit is on `main` and that the tag matches `gradle.properties`, runs the tests, then signs, uploads and releases the library. Use plain semantic versions, without a `v`.

A tag on a commit that is not on `main` is refused: delete the tag, merge, and tag the commit on `main`.

## By hand

The same from a machine, with the four values as Gradle properties (`mavenCentralUsername`, `mavenCentralPassword`, `signingInMemoryKey`, `signingInMemoryKeyPassword`) in `~/.gradle/gradle.properties`:

```sh
./gradlew :core:publishAndReleaseToMavenCentral
```

To look at what would be uploaded without uploading, this writes the artifacts to `core/build/staging-repo`. It needs no credentials:

```sh
./gradlew :core:publishAllPublicationsToStagingRepository
```
