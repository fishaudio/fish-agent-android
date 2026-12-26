# Fish Agent Android SDK

Voice calls with a [Fish Audio](https://fish.ai) agent in a native Android app, in Kotlin: realtime voice over WebRTC, live transcripts, text chat and client tools. It behaves like the [Web and React Native SDKs](https://github.com/fishaudio/fish-agent-sdk): the same session options, events, error codes and end reasons.

On top of the call it handles what a phone needs: a foreground service that keeps the microphone running while the app is in the background, audio routing between the loudspeaker, the earpiece and headsets, and a helper to ask for the microphone permission.

It has no UI and does not depend on Compose. You build the screen; the SDK gives you the state to show.

## Install

The SDK needs Android 7.0 (API 24) or later, and Kotlin 2.1 or newer in the app's build.

It is on [Maven Central](https://central.sonatype.com/artifact/com.fishaudio.agent/agent-android-core). It is built on LiveKit, and one of LiveKit's dependencies is only published on JitPack, so add JitPack to the repositories in `settings.gradle.kts`. The filter makes Gradle ask JitPack for `com.github.…` artifacts only:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com\\.github\\..*") }
        }
    }
}
```

Then add the SDK to your app module:

```kotlin
dependencies {
    implementation("com.fishaudio.agent:agent-android-core:1.1.0")
}
```

## Start a call

Keep the `Conversation`, and start its calls, somewhere that outlives an Activity instance, so that rotating the device ends neither a call nor the start of one:

```kotlin
class CallViewModel(application: Application) : AndroidViewModel(application) {
    val conversation = Conversation(application)

    fun startCall() {
        viewModelScope.launch {
            try {
                conversation.startSession(SessionAuth.AgentId("your-agent-id"))
            } catch (_: ConversationStartCancelledException) {
                // The user hung up while the call was starting.
            } catch (error: FishAgentException) {
                // error.code says why the call did not start. Keep it for the screen to show.
            }
        }
    }

    override fun onCleared() = conversation.close()
}
```

The SDK does not ask for the microphone permission. Ask first, for example when the user taps a button in a `ComponentActivity`:

```kotlin
lifecycleScope.launch {
    if (FishAgentPermissions.requestMicrophonePermission(this@CallActivity)) viewModel.startCall()
}
```

`SessionAuth.AgentId` calls a [public agent](https://docs.fish.audio/agents/deploy/public-agents), which needs no backend. For any other agent, your backend creates a session token with your API key, as [Authenticated sessions](https://docs.fish.audio/agents/deploy/authenticated-sessions) describes, and the app passes the response body to the SDK:

```kotlin
val token = SessionToken.fromJson(responseBodyFromYourBackend)
conversation.startSession(SessionAuth.Token(token))
```

Ask your backend in `startCall` too. A request made in the Activity's scope is cancelled when the device rotates, and the call never starts.

Do not ship an API key inside an app.

`conversation.status`, `mode` and `messages` are `StateFlow`s: collect them to show the call. `conversation.endSession()` hangs up.

## Resources

This SDK:

- **Guide:** [Android SDK](https://docs.fish.audio/agents/deploy/android) on docs.fish.audio.
- **Guide in this repository:** [`docs/android.md`](docs/android.md). It follows `main`, so it can describe what the release above does not have yet. The guide as it was for that release is [at its tag](https://github.com/fishaudio/fish-agent-android/blob/1.1.0/docs/android.md). What has not been checked on a phone yet is under [Limitations](docs/android.md#limitations).
- **Example app:** [`example`](example). It makes a call and puts everything the SDK offers on the screen.
- **Changelog:** [`CHANGELOG.md`](CHANGELOG.md). What it lists under *Unreleased* is on `main` only.

Voice agents:

- [Overview](https://docs.fish.audio/agents/overview) and [core concepts](https://docs.fish.audio/agents/concepts): agents, their published versions, and sessions.
- [Quickstart](https://docs.fish.audio/agents/quickstart): build an agent and talk to it.
- [Authenticated sessions](https://docs.fish.audio/agents/deploy/authenticated-sessions) and [public agents](https://docs.fish.audio/agents/deploy/public-agents): the two ways to start a call.
- [Client tools](https://docs.fish.audio/agents/build/client-tools): functions in your app that the agent can call.

Other platforms:

- **iOS:** [fish-agent-ios](https://github.com/fishaudio/fish-agent-ios)
- **Web, React and React Native:** [fish-agent-sdk](https://github.com/fishaudio/fish-agent-sdk)

## Contributing

[`CONTRIBUTING.md`](CONTRIBUTING.md) says how to build and test the SDK, and which rules its public API follows. Releases are described in [`RELEASING.md`](RELEASING.md).

## License

[MIT](LICENSE)
