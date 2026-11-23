# Releasing

The library is published to Maven Central as `com.fishaudio.agent:agent-android-core`. Versions here are this SDK's own; they do not follow the JavaScript packages.

Maven Central cannot take a release back. Fix forward with a new version.

## Once, before the first release

- **A Central Portal account** at [central.sonatype.com](https://central.sonatype.com), registered with a shared company address so the namespace does not belong to one person.
- **The namespace.** `com.fishaudio` has to be verified in the portal: add the namespace there and put the TXT record it shows on `fishaudio.com`. Whoever manages that domain's DNS has to do this once. The group and the Kotlin package (`com.fishaudio.agent`) follow from it and stay as they are.
- **A signing key.** Maven Central requires GPG signatures, and the public key has to be on a public keyserver.
- **Repository secrets** for the release workflow:

  | Secret | Value |
  |---|---|
  | `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` | A user token generated in the portal (not the login) |
  | `SIGNING_KEY` | The private key, in the form the [publish plugin](https://vanniktech.github.io/gradle-maven-publish-plugin/central/) describes for `signingInMemoryKey` |
  | `SIGNING_KEY_PASSWORD` | The key's passphrase |

## A release

1. Set `VERSION_NAME` in `gradle.properties`, the version in the install snippets of `README.md` and `docs/android.md`, and add a section to `CHANGELOG.md`.
2. Merge to `main`, then tag that commit with the plain version and push the tag:

   ```sh
   git tag 0.1.0 && git push origin 0.1.0
   ```

The `Release` workflow checks that the tag matches `gradle.properties`, runs the tests, then signs, uploads and releases the library. Use plain semantic versions, without a `v`.

## By hand

The same from a machine, with the four values as Gradle properties (`mavenCentralUsername`, `mavenCentralPassword`, `signingInMemoryKey`, `signingInMemoryKeyPassword`) in `~/.gradle/gradle.properties`:

```sh
./gradlew :core:publishAndReleaseToMavenCentral
```

To look at what would be uploaded without uploading, this writes the artifacts to `core/build/staging-repo`. It needs no credentials:

```sh
./gradlew :core:publishAllPublicationsToStagingRepository
```

## Not run yet

Signing and the upload have not been run: there was no account or key when this was written. The first release is the first real test of the workflow.
