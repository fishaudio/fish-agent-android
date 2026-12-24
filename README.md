# Fish Agent Android SDK

Voice calls with a [Fish Audio](https://fish.audio) agent in a native Android app, in Kotlin: realtime voice over WebRTC, live transcripts, text chat and client tools. It behaves like the [Web and React Native SDKs](https://github.com/fishaudio/fish-agent-sdk): the same session options, events, error codes and end reasons.

```kotlin
val conversation = Conversation(context)

if (FishAgentPermissions.requestMicrophonePermission(activity)) {
    // The session token comes from your backend.
    val token = SessionToken.fromJson(responseBodyFromYourBackend)
    conversation.startSession(SessionAuth.Token(token))
}
```

`conversation.status`, `mode` and `messages` are `StateFlow`s.

## Install

```kotlin
dependencies {
    implementation("com.fishaudio.agent:agent-android-core:1.0.0")
}
```

The app also needs the JitPack repository, for a dependency of LiveKit. The docs show where.

`agent-android-core` is the call itself: it has no UI and does not depend on Compose. UI components, when there are any, will be artifacts of their own on top of it.

- **Docs:** [`docs/android.md`](docs/android.md). They follow `main`, so they can describe what the release above does not have yet: the [changelog](CHANGELOG.md) lists that under *Unreleased*. The docs as they were for that release are [at its tag](https://github.com/fishaudio/fish-agent-android/blob/1.0.0/docs/android.md).
- **Example app:** [`example`](example)
- **Requirements:** Android 7.0 (API 24). The app is built with Kotlin 2.1 or newer.
- **iOS:** [fish-agent-ios](https://github.com/fishaudio/fish-agent-ios)

It has been checked on a Pixel 8 and an emulator. The docs list what was checked and what is still open.

## Working on it

```sh
./gradlew :core:testDebugUnitTest :core:lintDebug
```

The tests run on the JVM. They include:

- **Conformance fixtures** (`core/src/test/resources/fixtures`), the test cases every Fish Agent SDK runs. They are written in [fish-agent-sdk](https://github.com/fishaudio/fish-agent-sdk/tree/main/packages/protocol/fixtures) and copied here; do not edit the copy. `scripts/sync-fixtures.sh` replaces it, and a weekly job opens a pull request when the copy is behind.
- **Recordings** (`core/src/test/resources/livekit-recordings`), event sequences from real calls that the transport tests replay.

**Tests on a device** run on an Android emulator in CI ([`device-tests.yml`](.github/workflows/device-tests.yml)), on Android 7.0 and 16. They cover what the JVM tests cannot.

- [`core/src/androidTest`](core/src/androidTest) runs the SDK against the real system. It reads the merged manifest, puts the call service in the foreground, and fails a start with the real LiveKit room.
- [`example/device-tests`](example/device-tests) drives the example app through `adb`, in its debug and its minified release build. A local server stands in for the Fish API, so the tests need no backend and no key.

Every pull request runs them. To run them on a branch and read the result:

```sh
gh workflow run device-tests.yml --ref my-branch
gh run watch "$(gh run list --workflow device-tests.yml --branch my-branch --limit 1 --json databaseId --jq '.[0].databaseId')"
```

Each job uploads its test report and the app's log as an artifact (`gh run download`).

With an emulator running on your machine:

```sh
./gradlew :core:connectedDebugAndroidTest
(cd example && ./gradlew :app:assembleDebug :app:assembleRelease -PfishAgent.automation=true)
node --test example/device-tests/smoke.test.mjs
```

**The public API is recorded** in [`core/api/core.api`](core/api/core.api), and `./gradlew :core:apiCheck` (part of CI) fails when the code and the file differ. After a deliberate change to the API, run `./gradlew :core:apiDump` and commit the file, so the change shows in the pull request. Removing or changing something in that file breaks apps that use the SDK.

These rules keep additions from breaking them too.

- **No `data class` in the public API.** Its `copy` and `componentN` change shape with every new property. Public types are plain classes with their own `equals`, `hashCode` and `toString`; a test fails if `copy` or `componentN` shows up in the API file.
- **Types an app builds (the options) get a `Builder` and a block function**, and their constructors stay internal. Types only the SDK makes (events, messages, errors, session tokens) have internal constructors. A `Builder` is marked `@FishAgentDsl`, so a nested block cannot set the options of the block around it.
- **A type with a block function has a file of its own, named after it.** The block function is a top-level function, so the file's name is in the API as a class (`SessionOptionsKt`). A test fails if such a class holds anything but the function of its own type. Types without top-level functions can share a file.
- **A set of values that will grow is a class with constants, not an enum** (`EndReason`, `FishAgentErrorCode`, `FishAgentErrorStage`, `ToolCallSource`, `AudioOutputRoute`). A new enum value breaks every exhaustive `when` in an app. Such a class is `Serializable` with a fixed `serialVersionUID`, so it goes where an enum could (a `Bundle`, a field of an exception) and data written before a new constant still reads back. An enum is for a closed set, one that gets no new value in a minor release (`ConversationStatus`, `AgentMode`, `MessageRole`).
- **A family that will grow is an abstract class with an internal constructor, not a sealed one.** Events (`ConversationEvent`) and the ways to start a session (`SessionAuth`) are. An app cannot add to them, and its `when` needs an `else` branch.
- **No `const val` for a value that changes between releases.** A `const val` is copied into the app when the app is compiled, so `FishAgentSdk.VERSION` is a property.
- **API that is not settled is marked `@ExperimentalFishAgentApi`**, so an app has to opt in to use it.

These keep the inside free to change.

- **Names under `com.fishaudio.agent.internal` can change at any time.** A name that something outside the SDK holds on to stays out of that package, even when the class is internal. `FishCallService` is one, since its name is in every app's merged manifest.
- **Only `internal/transport/livekit` imports LiveKit.** A test checks it. The session talks to the interfaces in `internal/transport`, and no LiveKit type is in the public API.
- **A call's transport is found by name.** A session token names its transport, and `TransportRegistry` maps that name to a plugin. LiveKit is the plugin for `livekit`, and only the registry names it, which a test checks. Another transport is one more plugin and one more entry there.

Comments in the sources that name `packages/…` or `docs/protocol.md` mean files in fish-agent-sdk: the TypeScript SDK this one is ported from, and the protocol it follows.

Releases are described in [`RELEASING.md`](RELEASING.md).

## License

MIT
