# Fish Agent Android example

One screen that starts a voice call with an agent, shows the conversation and level meters for the agent's voice and the microphone, and lets you type, mute, switch the audio output, set the agent's volume and hang up. It uses the SDK in this repository.

The app never holds the Fish API key. It asks a backend for a session token and passes the response to the SDK.

## Run it

1. Start the token backend. It is the only place with the API key. A small one is in [`server/`](server):

   ```sh
   cd example/server
   cp .env.example .env.local   # FISH_API_KEY and FISH_AGENT_ID
   node --env-file=.env.local index.mjs
   ```

   It listens on port 3001. The agent needs a published version.

2. Open `example` in Android Studio and run the `app` configuration on an emulator, or from a terminal:

   ```sh
   cd example
   ./gradlew :app:installDebug
   ```

   On an emulator the app reaches the backend at `http://10.0.2.2:3001/agent-session`. On a phone, pass the address of your machine on the local network:

   ```sh
   ./gradlew :app:installDebug -PfishAgent.tokenUrl=http://192.168.1.20:3001/agent-session
   ```

3. Tap **Start call** and allow the microphone.

## What to look at

[`MainActivity.kt`](app/src/main/kotlin/com/fishaudio/agent/example/MainActivity.kt) is the whole app:

- `CallViewModel` holds the `Conversation`, so a call survives the Activity being recreated (rotation, for one).
- `startCall` asks for the microphone permission, fetches a session token and starts the call.
- `observe` turns the conversation's flows (`status`, `mode`, `micMuted`, `messages`) into what is on screen.
- The `get_device_info` client tool is passed when the `Conversation` is created. Add a client tool with that name to your agent to see it called. Any other client tool your agent calls goes to the fallback tool, which answers that the example has no tool of that name.
- `startPublicCall` shows a public agent, which needs no backend. It opts in to `ExperimentalFishAgentApi` for the `origin` option.

Two things in the project are for development only. Remove them in an app of your own: `android:usesCleartextTraffic` in the manifest (for the local backend over plain http), and the `includeBuild` block in `settings.gradle.kts` (an app gets the SDK from Maven Central).

The release build is minified with R8 and needs no extra rules for the SDK.

## Scripted checks

Debug builds can be driven with `adb`, so a call can be checked without touching the screen. Every state change and event is logged under the tag `FishExample`, and so are the loudest levels of each second in which the agent (`agent-level`) or the microphone (`microphone-level`) was heard, while the screen is visible.

```sh
adb logcat -s FishExample &
adb shell am start -n com.fishaudio.agent.example/.MainActivity --es cmd start
adb shell "am start -n com.fishaudio.agent.example/.MainActivity --es cmd msg --es text 'Where is my order?'"
adb shell am start -n com.fishaudio.agent.example/.MainActivity --es cmd hangup
```

Commands: `start`, `start-text` (no microphone), `start-public` (text is `agentId|serverUrl|origin`), `hangup`, `restart` (hang up and call again at once), `mute`, `unmute`, `msg`, `interrupt`, `route` (text is `auto`, `speaker` or `earpiece`), `volume` (text is a number from 0 to 1), `frames` (text is `on` or `off`: logs once a second how many audio frames each side of the call delivered). Grant the microphone first with `adb shell pm grant com.fishaudio.agent.example android.permission.RECORD_AUDIO`. To keep the commands in a release build, add `-PfishAgent.automation=true`.

Build with `-PfishAgent.echoCancellation=software` to make calls with WebRTC's software echo canceller instead of the phone's own. Build with `-PfishAgent.mutedSpeechDetection=true` to be told when you talk into a muted microphone: the app then shows "You are muted" and logs `muted-speech`, and a muted call sends silence where it otherwise mutes the microphone.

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

### Not checked yet

- Audio was not listened to. The device Android reports for call audio was read instead.
- The agent's volume. That the call is given the value is covered by unit tests; nobody has listened to a call at another volume.
- The audio frame listeners (the `frames` command): that frames arrive in a real call, at what rate and in what format.
- Speech into a muted microphone, with `-PfishAgent.mutedSpeechDetection=true`: that the notice appears, that nothing said while muted reaches the agent, and that unmuting brings the audio back.
- The level meters for the agent's voice and the microphone. Their arithmetic and their wiring to a call are covered by unit tests; they have not been watched during a call.
- A call with the software echo canceller. An emulator test creates and releases a room set up for it; nobody has listened to such a call.
- A wired or Bluetooth headset. Bluetooth needs the app to hold `BLUETOOTH_CONNECT` on Android 12 and later.
- An incoming phone call during a call: whether the microphone is released, whether the call resumes, and how it ends.
- Moving between Wi-Fi and cellular. The phone used had no cellular service.
- A client tool called by a real agent (the agent used has none configured; the tool path is covered by unit tests).
