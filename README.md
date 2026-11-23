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
    implementation("com.fishaudio.agent:agent-android-core:0.1.0")
}
```

The app also needs the JitPack repository, for a dependency of LiveKit. The docs show where.

`agent-android-core` is the call itself: it has no UI and does not depend on Compose. UI components, when there are any, will be artifacts of their own on top of it.

- **Docs:** [`docs/android.md`](docs/android.md)
- **Example app:** [`example`](example)
- **Requirements:** Android 7.0 (API 24)
- **iOS:** [fish-agent-ios](https://github.com/fishaudio/fish-agent-ios)

It has been checked on a Pixel 8 and an emulator. The docs list what was checked and what is still open.

## Working on it

```sh
./gradlew :core:testDebugUnitTest :core:lintDebug
```

The tests run on the JVM. They include:

- **Conformance fixtures** (`core/src/test/resources/fixtures`), the test cases every Fish Agent SDK runs. They are written in [fish-agent-sdk](https://github.com/fishaudio/fish-agent-sdk/tree/main/packages/protocol/fixtures) and copied here; do not edit the copy. `scripts/sync-fixtures.sh` replaces it, and a weekly job opens a pull request when the copy is behind.
- **Recordings** (`core/src/test/resources/livekit-recordings`), event sequences from real calls that the transport tests replay.

**The public API is recorded** in [`core/api/core.api`](core/api/core.api), and `./gradlew :core:apiCheck` (part of CI) fails when the code and the file differ. After a deliberate change to the API, run `./gradlew :core:apiDump` and commit the file, so the change shows in the pull request. Removing or changing something in that file breaks apps that use the SDK.

Two rules keep additions from breaking them too:

- **No `data class` in the public API.** Its `copy` and `componentN` change shape with every new property. Public types are plain classes with their own `equals`, `hashCode` and `toString`; a test fails if `copy` or `componentN` shows up in the API file.
- **Types an app builds (the options) get a `Builder` and a block function**, and their constructors stay internal. Types only the SDK makes (events, messages, errors, session tokens) have internal constructors.

Comments in the sources that name `packages/…` or `docs/protocol.md` mean files in fish-agent-sdk: the TypeScript SDK this one is ported from, and the protocol it follows.

Releases are described in [`RELEASING.md`](RELEASING.md).

## License

MIT
