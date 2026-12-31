# An app built with Kotlin 2.1

The SDK's docs say an app needs Kotlin 2.1 or newer. This is a small app built with Kotlin 2.1.0 that uses the SDK as it would be published. It is never installed: that it compiles is the check.

CI builds it on every pull request, after it has written the SDK's Maven artifacts. To run it yourself, from the repository root:

```sh
./gradlew :core:publishAllPublicationsToStagingRepository
cd compat/kotlin-2.1-app && ./gradlew assembleDebug
```

An app can also move LiveKit to a newer 2.x than the one the SDK names, and that LiveKit brings its own Kotlin classes and can bring a newer Kotlin standard library. `-PlivekitVersion=…` builds this app as one that did. The weekly job `LiveKit latest` does that with the newest LiveKit, so one that an app with Kotlin 2.1 cannot build with shows up there:

```sh
cd compat/kotlin-2.1-app && ./gradlew assembleDebug -PlivekitVersion=2.30.0
```

It needs JDK 17 to 24: the Gradle that runs Kotlin 2.1 does not run on a newer one. That is also why it has a Gradle wrapper of its own, with an older Android Gradle Plugin than the SDK's build.

A Kotlin compiler reads classes written for its own language version and for the next one. The SDK's build sets its language version to 2.2 and names the 2.2 standard library in its POM (`core/build.gradle.kts`), whichever Kotlin compiles it. When either moves past 2.2 this build fails with:

```text
Class 'com.fishaudio.agent.Conversation' was compiled with an incompatible version of Kotlin.
The actual metadata version is 2.3.0, but the compiler version 2.1.0 can read versions up to 2.2.0.
```

Raising what an app needs is a decision for a release, not something a build upgrade does. When it is made, this app's Kotlin version, `KotlinCompatibilityTest` and the requirement in `docs/android.md` move together.
