# Android SDK

The Android SDK adds voice calls with a Fish Audio agent to a native Android app, in Kotlin. It behaves like the [Web SDK](https://docs.fish.audio/agents/deploy/web-sdk) and the [React Native SDK](https://docs.fish.audio/agents/deploy/react-native): the same options, events, error codes and end reasons. On top of the call it handles what a phone needs:

- a [foreground service](background-calls.md) that keeps the microphone running while the app is in the background,
- [audio routing](audio.md#where-the-agent-plays) (loudspeaker, earpiece, headsets),
- a helper to ask for [the microphone permission](#the-microphone-permission).

It has no UI. You build the screen; the SDK gives you the state to show.

> **Status.** Calls, the microphone, audio routes, reconnection, and calls in the background and with the screen locked were checked on a Pixel 8. Headsets, phone-call interruptions and moving between Wi-Fi and cellular have not been checked yet. See [Limitations](#limitations).

> **Version.** This guide and the pages it links to under [Going further](#going-further) follow `main`, so they can describe what the release under [Install](#install) does not have yet. The [changelog](../CHANGELOG.md) lists that under *Unreleased*. To read the guide as it was for that release, open [`docs/android.md` at its tag](https://github.com/fishaudio/fish-agent-android/blob/1.1.0/docs/android.md).

## Requirements

- **Android 7.0 (API 24) or later.** Built against API 36.
- **Kotlin 2.1 or newer** in the app's build. The SDK's classes, and the Kotlin standard library it brings, are written for Kotlin 2.2, which a Kotlin 2.1 compiler reads and an older one does not.
- **Kotlin coroutines.** State is exposed as `StateFlow`, events as `SharedFlow`.
- **Your own backend** to create session tokens, or a public agent (see [Starting a session](#starting-a-session)). Do not ship an API key inside an app.
- **Tested with** `io.livekit:livekit-android` 2.30.0, Android Gradle Plugin 9.2 and Gradle 9.4, on a Pixel 8 with Android 17 and an Android 16 emulator. Other versions may work but are untested.

## Install

The SDK is built on LiveKit, and one of LiveKit's dependencies is only published on JitPack. Add JitPack to the repositories in `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Then add the SDK to your app module:

```kotlin
dependencies {
    implementation("com.fishaudio.agent:agent-android-core:1.1.0")
}
```

The SDK's manifest is merged into your app. It adds the permissions a call needs (`INTERNET`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`) and the call service, `com.fishaudio.agent.FishCallService`. Release builds need no extra R8 rules.

LiveKit's own manifest also declares the camera permission and a screen capture service, for video calls. The SDK takes both out again: a voice call uses neither, and the camera permission would hide your app from devices without a camera on Google Play. If your app uses the camera, declare `CAMERA` in its own manifest as usual; that declaration is kept.

## Starting a session

An app starts a call in one of two ways, the same two the Web SDK offers.

### From your backend (recommended)

The app asks your backend for a session token when the user starts a call. The backend calls `POST /v1/agent/sessions` with your API key and returns the response as is. [Authenticated sessions](https://docs.fish.audio/agents/deploy/authenticated-sessions) has backend examples in Node and Python. The same endpoint serves web and mobile.

Pass the response body to the SDK without picking fields out of it:

```kotlin
val token = SessionToken.fromJson(responseBody)
conversation.startSession(SessionAuth.Token(token))
```

During development, `localhost` is the phone, not your computer. On an emulator your computer is `10.0.2.2`. On a phone, forward the port with `adb reverse tcp:3001 tcp:3001`, after which the phone's `localhost:3001` is your computer's, or use your computer's LAN address. The LAN address takes a backend that listens on the network: the example's listens on your computer only, unless it is started with `LISTEN_HOST=0.0.0.0` ([`example/README.md`](../example/README.md)).

### Public agent

An agent with public access enabled takes sessions without a key or a backend. Pass its ID:

```kotlin
conversation.startSession(SessionAuth.AgentId("your-agent-id"))
```

If the agent has **Restrict origins** on, the server checks the request's `Origin` against the agent's allowed origins. An app sends none, so pass one that is on the list:

```kotlin
@OptIn(ExperimentalFishAgentApi::class)
suspend fun startRestrictedCall() {
    conversation.startSession(SessionAuth.AgentId("your-agent-id")) {
        origin = "https://www.example.com"
    }
}
```

Without it, a restricted agent answers `origin_forbidden`.

> **Experimental.** The `origin` option may change or be removed in a minor release: a dedicated way for apps to identify themselves may replace it. It is marked `@ExperimentalFishAgentApi`, and code that uses it does not compile without `@OptIn(ExperimentalFishAgentApi::class)`.

Anyone with the agent ID can start sessions, billed to the agent's owner. For a production app, especially one with signed-in users, prefer your backend: it decides who gets a token and can pass `end_user_id`. [React Native SDK](https://docs.fish.audio/agents/deploy/react-native#public-agent) says more about what a public agent exposes; all of it applies here.

## Quick start

Keep the `Conversation`, and start its calls, somewhere that outlives an Activity instance. Android recreates an Activity when the device rotates and at other configuration changes. A `Conversation` that is closed in `onDestroy` ends the call each time, and a token request made in the Activity's scope is cancelled with it, so the call never starts.

```kotlin
class CallViewModel(application: Application) : AndroidViewModel(application) {
    val conversation = Conversation(application)

    /** Why the last start failed, for whichever Activity is there to show it. */
    val startError = MutableStateFlow<Exception?>(null)

    fun startCall() {
        viewModelScope.launch {
            startError.value = null
            try {
                val token = SessionToken.fromJson(fetchTokenFromYourBackend())
                conversation.startSession(SessionAuth.Token(token))
            } catch (_: ConversationStartCancelledException) {
                // The user hung up while the call was starting.
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // A FishAgentException when the call did not start: its code says why. Anything else
                // is the request to your backend that failed, or an answer that is no session token.
                startError.value = error
            }
        }
    }

    override fun onCleared() = conversation.close()
}
```

```kotlin
// In an Activity or a composable's click handler:
lifecycleScope.launch {
    // The SDK does not ask for the microphone permission. Ask first: that takes the Activity.
    if (FishAgentPermissions.requestMicrophonePermission(activity)) viewModel.startCall()
}
```

Show the call from the flows:

```kotlin
conversation.status.collect { status -> /* IDLE, CONNECTING, CONNECTED, RECONNECTING, ENDED */ }
conversation.mode.collect { mode -> /* LISTENING, THINKING, SPEAKING */ }
conversation.messages.collect { messages -> /* the chat log, streaming entries included */ }
```

Hang up with `conversation.endSession()`. The example app in [`example`](../example) is one screen that does all of this.

## The microphone permission

`startSession` checks `RECORD_AUDIO` and does not ask for it: a permission dialog has to come from an Activity, and the SDK does not own one. Without the permission, a call that uses the microphone fails with `mic_permission_denied` before any session is created.

`FishAgentPermissions.requestMicrophonePermission(activity)` shows the system dialog if needed and returns whether the app holds the permission. It can be called at any time while the Activity is started, for example from a click handler. It needs a `ComponentActivity` (`AppCompatActivity` and Compose activities are). If the Activity is destroyed while the dialog is showing (a rotation, for one), the answer cannot reach the call: it returns whether the permission is held at that moment, usually `false`. Ask again, or check `hasMicrophonePermission` when the new Activity starts.

This is one step more than the React Native SDK, whose `startSession` asks by itself.

## Going further

The rest of the SDK, one page per topic:

| Page | What it covers |
|---|---|
| [`Conversation`](conversation.md) | Every member, the options, how a call goes, events, threads, and what stays compatible between versions. |
| [The call's audio](audio.md) | Levels for a meter, the agent's volume, where the agent plays (loudspeaker, earpiece, headsets), echo cancellation, speech into a muted microphone, the hold during a phone call, and the audio as PCM. |
| [Client tools](client-tools.md) | Functions of your app that the agent calls, and a fallback for tools known only at run time. |
| [Background calls](background-calls.md) | The foreground service that keeps a call running in the background, and its notification. |

## Limitations

- **Not checked yet:** wired and Bluetooth headsets, an incoming phone call during a call, and moving between Wi-Fi and cellular. [`example/README.md`](../example/README.md) lists what was checked on a phone and what was not.
- **Routes are types, not devices.** An app cannot choose between two Bluetooth headsets, and the SDK does not give a device's name.
- **`activeAudioOutput` is the route the call was last sent to.** On Android 7 to 11 it is `BLUETOOTH` from the moment the headset is asked for, also in the seconds its voice link takes to come up.
- **Bluetooth headsets are untested.** The SDK finds a headset and sends a call to it through Android's audio service. It uses no Bluetooth API, declares no Bluetooth permission and asks for none. Nobody has had a call on a Bluetooth headset yet, so it is not confirmed that one works in an app that does not hold `BLUETOOTH_CONNECT` (Android 12 and later).
- **Android 7 to 11 are checked on an emulator only.** There the SDK routes a call with the speakerphone switch and a Bluetooth voice link, in code of its own for these versions. An emulator test moves a call between the loudspeaker and the earpiece. No call was checked on a phone with one of these versions, with or without a headset.
- **A hold was not checked with a phone call.** An emulator test takes the audio from a call with another player and gives it back. Nobody has taken a phone call during a call on a phone yet.
- **An end forced by your backend is reported as `user_hangup`.** That is the reason the runtime announces for `POST /v1/agent/sessions/{id}/end`.

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| The build cannot find `com.github.davidliu:audioswitch` | JitPack is missing from the repositories. See [Install](#install). |
| `mic_permission_denied` from `startSession` | The app does not hold `RECORD_AUDIO`. Call `FishAgentPermissions.requestMicrophonePermission` first. |
| `IllegalStateException`: another Conversation has a call in progress | Only one call runs per app. End the other call, or use one `Conversation` for the app. |
| A public agent fails with `origin_forbidden` | The agent restricts origins. Pass `origin`, matching one of its allowed origins exactly (scheme, host and port). |
| The token request fails on an emulator or phone | `localhost` is the device. Use `10.0.2.2` on an emulator. On a phone, forward the port with `adb reverse tcp:3001 tcp:3001`, or use your computer's LAN address with a backend that listens on the network: the example's does only when it is started with `LISTEN_HOST=0.0.0.0`. Plain `http` also needs `android:usesCleartextTraffic="true"` during development. |
| The agent stops hearing the user in the background | The call service is not running: `callNotification` is `null`, or the service was refused because the call started while the app was in the background. |
| No call notification | The app does not hold `POST_NOTIFICATIONS`. The service still runs. |
| The call ends when the phone rotates or the screen turns off | The `Conversation` is held by the Activity and closed in `onDestroy`. Hold it in a ViewModel. |
| A call never starts when the phone rotates right after the tap, or its failure is not shown | The request to your backend runs in the Activity's scope and is cancelled with the Activity. Make it, and call `startSession`, in the ViewModel's scope, as in the [quick start](#quick-start). |
