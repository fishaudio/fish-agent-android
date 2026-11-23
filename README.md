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
    implementation("com.fishaudio.agent:agent-android:0.1.0")
}
```

The app also needs the JitPack repository, for a dependency of LiveKit. The docs show where.

- **Docs:** [`docs/android.md`](docs/android.md)
- **Example app:** [`example`](example)
- **Requirements:** Android 7.0 (API 24)
- **iOS:** [fish-agent-ios](https://github.com/fishaudio/fish-agent-ios)

It has been checked on a Pixel 8 and an emulator. The docs list what was checked and what is still open.

## Working on it

```sh
./gradlew :agent:testDebugUnitTest :agent:lintDebug
```

The tests run on the JVM. They include:

- **Conformance fixtures** (`agent/src/test/resources/fixtures`), the test cases every Fish Agent SDK runs. They are written in [fish-agent-sdk](https://github.com/fishaudio/fish-agent-sdk/tree/main/packages/protocol/fixtures) and copied here; do not edit the copy. `scripts/sync-fixtures.sh` replaces it, and a weekly job opens a pull request when the copy is behind.
- **Recordings** (`agent/src/test/resources/livekit-recordings`), event sequences from real calls that the transport tests replay.

Comments in the sources that name `packages/…` or `docs/protocol.md` mean files in fish-agent-sdk: the TypeScript SDK this one is ported from, and the protocol it follows.

Releases are described in [`RELEASING.md`](RELEASING.md).

## License

MIT
