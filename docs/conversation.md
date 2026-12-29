# `Conversation`

> Part of the [Android SDK guide](android.md). Like the guide, this page follows `main`.

One object for the app's calls. It can make any number of calls, one at a time.

```kotlin
Conversation(context, defaults = SessionOptions(), options = ConversationOptions())
```

## Members

| Member | |
|---|---|
| `status: StateFlow<ConversationStatus>` | `IDLE` before the first call and after a failed start. Stays `ENDED` after a call until the next one starts. |
| `mode: StateFlow<AgentMode>` | What the agent is doing. |
| `micMuted: StateFlow<Boolean>` | |
| `onHold: StateFlow<Boolean>` | Whether the call is on hold while another app has the audio. See [Hold](audio.md#hold). |
| `audioOutput: StateFlow<AudioOutputRoute>` | The route that was asked for. See [Where the agent plays](audio.md#where-the-agent-plays). |
| `activeAudioOutput: StateFlow<AudioOutputRoute?>` | The route the call plays on: `SPEAKER`, `EARPIECE`, `WIRED_HEADSET` or `BLUETOOTH`, never `AUTO`. `null` without a call. |
| `availableAudioOutputs: StateFlow<Set<AudioOutputRoute>>` | The routes the call can play on right now. Empty without a call. |
| `outputLevel: StateFlow<Float>` | How loud the agent's voice is, from 0 to 1. Measured only while collected; see [Audio levels](audio.md#audio-levels). |
| `inputLevel: StateFlow<Float>` | How loud the microphone is, on the same scale and under the same rule. 0 while muted and during a hold. |
| `outputVolume: StateFlow<Float>` | How loud the agent plays in this conversation's calls, from 0 to 1. Starts at 1. |
| `messages: StateFlow<List<ChatMessage>>` | The chat log of the current call, streaming entries included (`isFinal` is false while one is streaming). It stays after the call and is emptied when the next call starts. |
| `endReason: StateFlow<EndReason?>` | Why the last call ended. |
| `events: SharedFlow<ConversationEvent>` | What happened. Nothing is replayed; see [Events](#events). |
| `sessionId`, `isSpeaking` | |
| `transcript: List<TranscriptSegment>` | Every transcript segment of the current or last call, in conversation order. A snapshot, later segments are not added to it. |
| `suspend startSession(auth, configure)` | Starts a call. Returns the session ID once connected. |
| `suspend endSession()` | Hangs up. Safe at any time. |
| `suspend setMicMuted(muted)` | Also while a call starts: a call muted then captures nothing until it is unmuted. During a hold the choice applies when the call resumes. |
| `sendUserMessage(text, audio = false)` | A typed message. The agent answers in text only unless `audio` is true. |
| `sendUserActivity()`, `interrupt()` | |
| `setAudioOutput(route)` | `AUTO`, `SPEAKER`, `EARPIECE`, `WIRED_HEADSET` or `BLUETOOTH`, during a call or before one. During a call the route has to be one of `availableAudioOutputs`, or `AUTO`. |
| `setOutputVolume(volume)` | How loud the agent plays, from 0 to 1, during a call or before one. See [The agent's volume](audio.md#the-agents-volume). |
| `setAgentAudioFrameListener(listener)` | Who receives the agent's audio as PCM, or `null`. See [The call's audio as PCM](audio.md#the-calls-audio-as-pcm). |
| `setMicrophoneAudioFrameListener(listener)` | The same for the microphone's audio. |
| `registerClientTool(name, handler)` | For the current call and every later one. See [Client tools](client-tools.md). |
| `unregisterClientTool(name)` | Removes a tool, for the current call and every later one. |
| `setFallbackClientTool(handler)` | The tool for calls to tools that have no handler of their own. `null` removes it. |
| `close()` | Ends the call and releases the conversation. |

## Options

`SessionOptions` has the same fields as the Web SDK's [session options](https://docs.fish.audio/agents/deploy/web-sdk#options): `origin`, `serverUrl`, `language`, `timezone`, `context`, `overrides`, `dynamicVariables`, `endUserId`, `metadata`, `toolEvents`, `clientTools`, `clientToolTimeout` and `microphone`, and one of its own, `fallbackClientTool` (see [A fallback tool](client-tools.md#a-fallback-tool)). `clientToolTimeout` is a `kotlin.time.Duration` (`15.seconds` by default) where the Web SDK counts milliseconds. `ConversationOptions` holds what the phone needs around calls: `audioOutput` (an `AudioOutputRoute`, in the package `com.fishaudio.agent.audio`), `callNotification`, `echoCancellation` (see [Echo cancellation](audio.md#echo-cancellation)), `mutedSpeechDetection` (see [Speech into a muted microphone](audio.md#speech-into-a-muted-microphone)) and `holdOnAudioFocusLoss` (see [Hold](audio.md#hold)).

Options are built in a block, and a call can adjust the conversation's defaults the same way:

```kotlin
val conversation = Conversation(
    context,
    defaults = SessionOptions { language = "ja" },
    options = ConversationOptions { audioOutput = AudioOutputRoute.SPEAKER },
)

conversation.startSession(auth) { microphone = false }
```

Inside a block, a name is the option. When a variable of yours has the same name, write `this.origin = origin`. A nested block (`overrides = SessionOverrides { … }`) sets only its own options, and naming one of the outer block there does not compile.

## How a call goes

- A second `startSession` while one is on its way, or during a live call, joins that call. While a call is being hung up, `startSession` starts the next one, which waits for the call before to leave the room.
- `endSession` shows the call as ended at once: `status` is `ENDED`, with `endReason` `USER_HANGUP` for a call that had connected. Nothing more is sent to it, and no client tool runs: one the agent calls then is not run, and one at work sends no result. `endSession` returns once the call has left the room and released the phone.
- `endSession` during a start stops it where it is, before the microphone is captured if the call had not got that far: `startSession` throws `ConversationStartCancelledException`, and the session, if one was created, is closed.
- A failed start puts `status` back to `IDLE`.
- `sendUserMessage` and `setMicMuted` also work while a call starts. A message is held until the agent is ready, and a mute is made before the microphone is captured. `sendUserActivity` and `interrupt` do nothing until the call has connected. None of them does anything when there is no call, or once it is hung up.
- The start belongs to the conversation. Cancelling the coroutine that called `startSession` stops the wait, not the call. Call `endSession` to hang up.

## Events

`events` carries the same events as the Web SDK's [event reference](https://docs.fish.audio/agents/deploy/web-sdk#events), as subclasses of `ConversationEvent`, and three of its own: `MutedSpeech` (see [Speech into a muted microphone](audio.md#speech-into-a-muted-microphone)), `AudioOutputChange` (see [Where it plays right now](audio.md#where-it-plays-right-now)) and `HoldChange` (see [Hold](audio.md#hold)). It replays nothing: an event emitted before you started collecting is gone, so read state from the flows. A collector that falls more than 256 events behind loses the oldest ones.

## One call per app

Only one call can run in a process at a time, whichever `Conversation` makes it. A second conversation's `startSession` throws `IllegalStateException` until the first call has ended. The call service and the audio session are shared by the whole process.

## Threads

Methods can be called from any thread. The flows are updated on the main thread, and client tools run there. Move slow work in a tool to another dispatcher.

## Compatibility

The public API is recorded in the repository and checked on every build. Options are built in blocks and events are made only by the SDK, so a new option or a new field on an event does not break an app built against an older version. What can gain cases in a minor release is shaped so that your code already handles a case it does not know.

- **Events.** `ConversationEvent` is not a sealed class, so a `when` over events has an `else` branch.
- **End reasons, error codes, error stages, tool sources, audio routes and echo cancellation modes.** `EndReason`, `FishAgentErrorCode`, `FishAgentErrorStage`, `ToolCallSource`, `AudioOutputRoute` and `EchoCancellationMode` are classes with constants, not enums. Compare with the constants (`reason == EndReason.USER_HANGUP`) and keep an `else` branch. Their `value` is the text the API and the other SDKs use (`"user_hangup"`), which is also how this page writes them.

`ConversationStatus`, `AgentMode` and `MessageRole` are enums. They are closed sets, and a minor release adds no value to them, so a `when` over one of them needs no `else` branch.

## Left out

As in the React Native SDK, the browser-only members are not there: `startAudio`, `setInputDevice`, `setOutputDevice`, the frequency data, and the screen wake lock. The levels have other names: `inputLevel` and `outputLevel` are the Web SDK's `getInputVolume()` and `getOutputVolume()`, because on Android volume is how loud something plays. There is also no `getRoom()`: no LiveKit type appears in the SDK's API, so your app can move to a newer LiveKit 2.x without the SDK changing.
