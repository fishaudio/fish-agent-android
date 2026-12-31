# Fish Agent Android example

An app that makes a voice call with an agent and puts everything the SDK offers on the screen, to read as a sample and to try each feature by hand. It uses the SDK in this repository.

As it comes, the app never holds the Fish API key. It asks a backend for a session token and passes the response to the SDK, which is what an app of your own does.

## Run it

1. Start the token backend. It is the only place with the API key. A small one is in [`server/`](server):

   ```sh
   cd example/server
   cp .env.example .env.local   # FISH_API_KEY and FISH_AGENT_ID
   node --env-file=.env.local index.mjs
   ```

   It listens on port 3001, on this machine only: whoever reaches it gets session tokens for your agent. The agent needs a published version.

2. Open `example` in Android Studio and run the `app` configuration on an emulator, or from a terminal:

   ```sh
   cd example
   ./gradlew :app:installDebug
   ```

   On an emulator the app reaches the backend at `http://10.0.2.2:3001/agent-session`, which is the default. A phone has two ways:

   - Over the USB cable, with nothing opened to the network. `adb reverse` makes the phone's own port 3001 lead to your machine's:

     ```sh
     adb reverse tcp:3001 tcp:3001
     ./gradlew :app:installDebug -PfishAgent.tokenUrl=http://localhost:3001/agent-session
     ```

   - Over the local network. Start the backend with `LISTEN_HOST=0.0.0.0`, so that it listens on every interface, and pass the address of your machine. Do this on a network you trust: everyone on it can then get session tokens.

     ```sh
     LISTEN_HOST=0.0.0.0 node --env-file=.env.local index.mjs
     ./gradlew :app:installDebug -PfishAgent.tokenUrl=http://192.168.1.20:3001/agent-session
     ```

3. Tap **Start call** and allow the microphone.

## Try every feature

The call screen has the call itself. **Settings**, at its top, has the options a call starts with.

| To try | Where |
|---|---|
| Start a call, hang up, hang up and call again at once | **Start call**, **Hang up**, **Call again** |
| The call's status, what the agent is doing, why the last call ended, the session's ID | The two lines at the top. The ID can be selected and copied. |
| Mute and unmute | **Mute** |
| Stop the agent's reply | **Interrupt** |
| How loud the agent and the microphone are | The two bars |
| A typed message, answered in text or aloud | The field at the bottom, with **Spoken reply** |
| Telling the agent the user is active | Typing in that field does it, at most once a second, and the Events tab shows each time |
| The chat log, streaming entries included | **Chat** |
| The transcript segments as the SDK holds them | **Transcript** |
| Every event of the call, with the time | **Events** |
| Where the agent plays, how loud, and both sides' audio as frames | **Audio** |
| A call without the microphone, the client tools and their timeout | Settings, **Call** |
| A token backend, a public agent with or without an origin, another API server | Settings, **Session** |
| Language, time zone, end user ID, dynamic variables, metadata, the overrides | Settings, **What the session is created with** |
| The audio output a call starts on, the software echo canceller, muted-speech detection, a call with no notification and no service | Settings, **Conversation** |

A setting is stored when it is changed and read when the next call starts. A `Conversation` keeps the options it was made with, so a change under **Conversation** makes a new one at that moment, between calls.

The first **Start call** on Android 13 and later asks to allow notifications, which the call notification needs to be visible. The call works either way.

## Test builds

A build for testers can carry an API key and an agent, so that the APK makes calls with no token backend running:

```sh
./gradlew :app:assembleRelease -PfishAgent.testApiKey="$KEY" -PfishAgent.testAgentId="$AGENT" -PfishAgent.buildLabel="$(git rev-parse --short HEAD)"
```

Such a build starts with **API key in the app** chosen under Settings, **Session**: the app creates the session itself, the way a backend would, and then starts the call from the token as any app does. The settings screen says that the APK carries a key, and shows the build label.

Anyone who has that APK can read the key out of it. Use a key made for testing, on an account whose credit you would let the testers spend, and give the APK only to people who may use that key. Never ship an app of your own this way. A build without the two properties has no key in it; a tester can still type one in the settings, where it stays on that phone.

## What to look at

- [`MainActivity.kt`](app/src/main/kotlin/com/fishaudio/agent/example/MainActivity.kt) is the screen of the call. `startCall` asks for the microphone permission and hands the start to the ViewModel. `observe` turns the conversation's flows (`status`, `mode`, `micMuted`, `messages`, `events`) into what is on screen. The Audio tab shows the route the call plays on (`activeAudioOutput`) and lets the user ask for one of those it can play on (`availableAudioOutputs`).
- [`CallViewModel.kt`](app/src/main/kotlin/com/fishaudio/agent/example/CallViewModel.kt) holds the `Conversation`, so a call survives the Activity being recreated (rotation, for one). Its `startCall` gets the session and starts the call in the ViewModel's scope, so a start survives that too, and it keeps the error a start ends with for the Activity that is there then. The `get_device_info` client tool is passed when the `Conversation` is created. Add a client tool with that name to your agent to see it called. Any other client tool your agent calls goes to the fallback tool, which answers that the example has no tool of that name.
- [`Sessions.kt`](app/src/main/kotlin/com/fishaudio/agent/example/Sessions.kt) has the three ways a call gets its session: a token backend, a public agent, which needs no backend, and the API key of a test build.
- [`Settings.kt`](app/src/main/kotlin/com/fishaudio/agent/example/Settings.kt) lists the settings and turns them into the SDK's options. `CallViewModel` opts in to `ExperimentalFishAgentApi` for the `origin` option of a public agent.

Two things in the project are for development only. Remove them in an app of your own: `android:usesCleartextTraffic` in the manifest (for the local backend over plain http), and the `includeBuild` block in `settings.gradle.kts` (an app gets the SDK from Maven Central).

The release build is minified with R8 and needs no extra rules for the SDK.

## Scripted checks

Debug builds can be driven with `adb`, so a call can be checked without touching the screen. Every state change and event is logged under the tag `FishExample`, and so are the loudest levels of each second in which the agent (`agent-level`) or the microphone (`microphone-level`) was heard, while the screen is visible.

```sh
adb logcat -s FishExample &
adb shell am start -n com.fishaudio.agent.example/.CommandActivity --es cmd start
adb shell "am start -n com.fishaudio.agent.example/.CommandActivity --es cmd msg --es text 'Where is my order?'"
adb shell am start -n com.fishaudio.agent.example/.CommandActivity --es cmd hangup
```

Commands come only from `adb`. A command can start a call and, with `set`, say where the app sends an API key, so another app on the phone must not be able to send one. [`CommandActivity`](app/src/main/kotlin/com/fishaudio/agent/example/Commands.kt) takes them, and its manifest entry asks the sender for the `DUMP` permission, which `adb`'s shell holds and an app cannot get. The main screen, which any app can start, reads nothing from the Intent that starts it.

Commands: `start`, `start-text` (no microphone), `start-public` (text is `agentId|serverUrl|origin`), `start-key` (text is `apiKey|agentId|serverUrl`; the text of this one is not logged), `hangup`, `restart` (hang up and call again at once), `mute`, `unmute`, `msg`, `interrupt`, `route` (text is `auto`, `speaker`, `earpiece`, `wired_headset` or `bluetooth`), `volume` (text is a number from 0 to 1), `frames` (text is `on` or `off`: logs once a second how many audio frames each side of the call delivered), `tab` (text is `chat`, `transcript`, `events` or `audio`), `settings` (opens the settings screen, which logs `settings shown`), `set` (text is `name=value`: stores a setting under the name it has in [`Settings.kt`](app/src/main/kotlin/com/fishaudio/agent/example/Settings.kt), for example `mutedSpeechDetection=true`). The app logs `conversation echoCancellation=… mutedSpeechDetection=…` for the `Conversation` it starts with and for each one it makes after that, `routes active=… available=…` each time the route a call plays on, or the routes it could play on, change, and `hold onHold=…` when a call is put on hold or resumes. `start`, `start-text` and `restart` get the session the way the settings say, which is the token backend unless that was changed. Grant the microphone first with `adb shell pm grant com.fishaudio.agent.example android.permission.RECORD_AUDIO`. To keep the commands in a release build, add `-PfishAgent.automation=true`.

The software echo canceller and muted-speech detection are settings of the app. A build can also start with them on: `-PfishAgent.echoCancellation=software` makes calls with WebRTC's software echo canceller instead of the phone's own, and `-PfishAgent.mutedSpeechDetection=true` tells you when you talk into a muted microphone. The app then shows "You are muted" and logs `muted-speech`, and a muted call sends silence where it otherwise mutes the microphone. A scripted check turns the detection on without another build with the command `set` and the text `mutedSpeechDetection=true`. It holds from the next call on.

[`device-tests`](device-tests) runs checks like these by itself on an emulator, in CI and on your machine. The repository's README says how.

## What has been checked

Against a production agent, on 2026-11-21.

### On a Pixel 8 (Android 17)

The microphone was checked by playing a sentence from a computer's speakers next to the phone and reading the user's transcript.

| Check | Result |
|---|---|
| A call connects, the opening line plays and its transcript arrives | Pass (9 of 9 calls) |
| The microphone captures: speech near the phone arrives as the user's transcript and the agent answers it | Pass |
| Switching the audio output during a call | Pass. Android's communication device is the speaker for `auto` and `speaker` and the earpiece for `earpiece`. Not listened to. |
| With the app in the background, the agent still hears the user, and the microphone foreground service is running | Pass |
| With the screen off and the phone locked, the agent still hears the user, and the service is running | Pass |
| After hanging up, the service is gone | Pass |
| A call started without the microphone runs no service; unmuting starts it, and speech after the unmute is transcribed and answered | Pass |
| The microphone captures on a second call in the same app run | Pass |
| A call ended by the backend ends the call in the app and stops the service | Pass |
| Airplane mode for 12 seconds: reconnecting, then connected again, and the agent hears the user afterwards | Pass |
| Airplane mode for 40 seconds: reconnecting, then connected again | Pass. The agent had given up on the silence by then and hung up shortly after, which the app reported as `agent_hangup`. |
| The minified release build completes a call and captures the microphone | Pass |

### On an Android 16 emulator (API 36, arm64)

| Check | Result |
|---|---|
| A typed message is sent and answered | Pass |
| Mute and unmute | Pass |
| The call survives the screen rotating and turning off, and the service keeps running with the screen off | Pass |
| A public-agent request sends `Origin` when given and leaves it out otherwise | Pass (against a local server that echoes the headers) |

One start of the release build on the emulator failed with a 20 second timeout in this app's own request to the local token backend, before the SDK was called. It did not happen again and the cause was not found.

### On an Android 16 emulator (API 36, x86_64), in scripted calls on 2026-12-21

Speech was a synthesized sentence played into the emulator's microphone.

| Check | Result |
|---|---|
| The agent's opening line shows in `outputLevel` and arrives at the agent's frame listener | Pass. Frames of 48000 Hz, 1 channel and 480 samples, about 100 a second. |
| Speech shows in `inputLevel` and arrives at the microphone's frame listener | Pass. Frames of 8000 Hz, 1 channel and 80 samples, about 100 a second. That is the emulator's rate; a phone's was not measured. |
| Speech into a muted microphone does not reach the agent, and speech after unmuting does | Pass |
| The same with muted-speech detection on, and the muted speech raises `muted-speech` | Pass. Five sentences in a row while muted: five events, no transcript. |
| The microphone's frame listener is not called while muted, with and without the detection | Pass |

The emulator's microphone goes silent in the middle of a call when the emulator stalls for longer than the 40 ms of capture its virtual sound card holds, which is common in the first minute or two after it boots. The card then hands all its buffers back at once, the sound driver in the guest reads a full lap as no progress, and capture stays stuck: the audio HAL logs `pcm_readi failed` and fills in silence until an app records anew. Pausing the emulator process for 50 ms does it every time, and a kernel trace in the guest shows the stuck position; it happens without muting and without the detection too. So a check that plays into the microphone has to look for it.

### On Android 7 and Android 16 emulators (API 24 and 36, x86_64), in scripted checks on 2026-12-23

These are the checks of the tabs, the settings screen and the test builds. The screens were looked at in pictures the checks took, on a screen 320 dp wide.

| Check | Result |
|---|---|
| Every tab and the settings screen open, in the debug and the minified release build | Pass. The four buttons and the four tabs keep their names on one line. |
| With the keyboard up, the message field stays in view | Pass on Android 16, which draws an app behind the keyboard. On Android 7 the keyboard did not come up in the check. |
| A call started with an API key asks for the session with that key and the agent's ID, and the key is not in the app's log | Pass (against a local server) |
| A changed conversation setting makes a new `Conversation` when the next call starts, and the screen follows it | Pass, there and back |
| The scripted calls against a production agent (text, the call service in the background and with the screen off, a network loss, the microphone, levels and audio frames, mute, muted-speech detection, the release build) still pass with the app as it is now | Pass, 14 of 14, on Android 16 |
| A build with a key and an agent inside makes a call with no token backend running | Pass, on Android 16 |

### Not checked yet

- The tabs and the settings screen on a phone. Nobody has used them by hand; they were looked at in pictures from an emulator.
- What the session settings do to a call: language, time zone, end user ID, dynamic variables, metadata and the overrides. For a public agent they are the SDK's options, which unit tests cover. With an API key they go into a request this app writes, and only the agent's ID in it is checked.
- A spoken reply to a typed message, and telling the agent that the user is typing. The screen calls the SDK for both; no call has been made with either.
- A call that starts on another audio output, one with no call notification, and another client tool timeout.
- The dialog that asks to allow notifications.
- Audio was not listened to. The device Android reports for call audio was read instead.
- The agent's volume. That the call is given the value is covered by unit tests; nobody has listened to a call at another volume.
- The audio frame listeners on a phone: the microphone's format and rate there.
- Muted-speech detection on a phone, with a person talking: the checks above used one synthesized sentence, and looked at the logged event, not at the notice on the screen.
- The level meters on the screen. The levels the app logs were checked in calls on the emulator; nobody has watched the bars.
- A call with the software echo canceller. An emulator test creates and releases a room set up for it; nobody has listened to such a call.
- A wired or Bluetooth headset.
- A phone with Android 7 to 11, where the SDK routes a call in another way than on Android 12 and later. Those versions ran on the emulator only.
- An incoming phone call during a call: whether the call is held, whether it resumes, and how it ends when the phone call is a long one.
- Moving between Wi-Fi and cellular. The phone used had no cellular service.
- A client tool called by a real agent (the agent used has none configured; the tool path is covered by unit tests).
