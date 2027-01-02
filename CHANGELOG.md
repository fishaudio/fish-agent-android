# Changelog

## 1.2.0

A call's audio on the phone is now the SDK's own work: it sets the phone up for a call, sends the call to a route, follows headsets as they come and go, and holds the call while another app has the audio, a phone call for one. An app can read where a call plays and where it can, and send it to a headset. The API only adds to 1.1.0, so an app built against 1.1.0 needs no change to build and run with this release. Three behaviours are different, listed below as **Changed**. The first two are in every call.

- **Where the agent's voice plays, and where it can.** `Conversation.activeAudioOutput` is the route the call plays on, and `availableAudioOutputs` the routes it can play on right now, for a picker. `ConversationEvent.AudioOutputChange` reports each change of either, a headset that is connected or removed for one. `audioOutput` is still the route that was asked for.
- **Headsets as routes.** `AudioOutputRoute.WIRED_HEADSET` is a headset on a cable or by USB, and `AudioOutputRoute.BLUETOOTH` a Bluetooth headset, and on Android 12 and later also a Bluetooth hearing aid.
- **Changed:** the SDK sets up the phone's audio for a call itself, where LiveKit's audio handling did it before. It puts the phone in communication mode, asks for audio focus and sends call audio to its route, and it puts the phone back when the call ends. On Android 12 and later it names the device with Android's communication-device API. On Android 7 to 11 it uses the speakerphone switch and a Bluetooth voice link. `AUTO`, `SPEAKER` and `EARPIECE` choose the same routes as before, with these differences on Android 7 to 11:
  - A Bluetooth headset is found in Android's list of audio devices, which asks for no Bluetooth permission. Before, it was found through Android's Bluetooth API, and an app without the permission that API asked for never played a call on one.
  - A USB headset counts as a wired headset.
  - A Bluetooth headset whose voice link is not up after 5 seconds is passed over and the call plays on the next route. The headset is tried again once it is connected anew, or when the app asks for another route or for that route again. A link that drops during a call is asked for again and has the same 5 seconds.
- **Changed: a call is held while another app has the audio for a while**, an incoming phone call for one. Its microphone is muted for the agent, the agent is silent and what it was saying is interrupted, and the call resumes by itself when Android gives the audio back. `Conversation.onHold` is the state and `ConversationEvent.HoldChange` reports each start and end. `micMuted` and `outputVolume` do not change with a hold. In 1.1.0 and before a call took no notice of other apps' audio and went on beside a phone call; `ConversationOptions { holdOnAudioFocusLoss = false }` keeps that. The SDK sends the agent nothing during a hold, so an agent that hangs up after a time of silence ends a call that is held for longer.
- **Changed:** during a call, `setAudioOutput` with a route the call cannot play on is not taken anymore: nothing changes, and `events` has an `Error` with the code `DEVICE_CHANGE_FAILED`. Before, `EARPIECE` on a tablet was taken and played on the loudspeaker. Before a call any route is still taken, and such a call still plays where it can.
- **Fixed:** `setAudioOutput(AudioOutputRoute.AUTO)` during a call kept the call on the route it found at that moment, so a headset connected afterwards was not used. `AUTO` now follows headsets whenever it was chosen.

## 1.1.0

A call's audio is now something an app can use: its levels, its PCM frames, the agent's volume, a notice when the user speaks into a muted microphone, and a choice of echo canceller. Client tools gain a fallback and can be removed. The API only adds to 1.0.0, so an app built against 1.0.0 needs no change to build and run with this release. One behaviour is different, listed below as **Changed**.

- **The call's audio as PCM.** `Conversation.setAgentAudioFrameListener` and `setMicrophoneAudioFrameListener` hand each side of a call's audio to an `AudioFrameListener` as `AudioFrame`s of 16-bit PCM, to record, draw or analyse it. The listener runs on an audio thread and a frame is valid only during the callback.
- **Speech into a muted microphone.** With `ConversationOptions { mutedSpeechDetection = true }`, `events` carries `ConversationEvent.MutedSpeech` when the user talks while muted, at most once every 3 seconds, so that an app can say "you are muted". Off by default. With it on, a muted call sends silence from a microphone that stays on, where it otherwise mutes the microphone's track.
- **The agent's volume.** `Conversation.setOutputVolume(volume)` sets how loud the agent plays in the conversation's calls, from 0 to 1, and `outputVolume` is the current value. The phone's volume setting is not touched. `outputLevel` is measured before it.
- **The microphone's level.** `Conversation.inputLevel` follows how loud the microphone is, on the same scale and under the same rule as `outputLevel`. It is 0 while the microphone is muted.
- **Echo cancellation mode.** `ConversationOptions { echoCancellation = EchoCancellationMode.SOFTWARE }` makes calls use WebRTC's software echo canceller instead of the phone's own, for phones on which the agent hears itself. The default, `AUTO`, sets the microphone up as before.
- **The agent's voice level.** `Conversation.outputLevel` is a `StateFlow<Float>` from 0 to 1 that follows how loud the agent's voice is, for a waveform or an orb. It is measured on the phone from the call's audio, and only while the flow is collected.
- **A fallback client tool.** `SessionOptions { fallbackClientTool = … }` and `Conversation.setFallbackClientTool(handler)` set one tool that answers every call to a tool with no handler of its own. The tool's name is in `ClientToolContext.toolName`. Without a fallback, such a call fails as before.
- **`Conversation.unregisterClientTool(name)`** removes a tool, for the current call and every later one.
- **Changed:** `endSession` shows the call as ended as soon as it is called: `status` becomes `ENDED` with `endReason` `USER_HANGUP`, and `StatusChange` and `Disconnect` are emitted then. It still returns once the call has left the room. Until now `status` stayed `CONNECTED` until the room was left, which takes up to 2 seconds while the connection is being restored.
- **Fixed:** a tool registered with `registerClientTool` while a call was still starting was not used in that call.
- **Fixed:** a tool registered with `registerClientTool` under the name of a tool in the conversation's default options replaced it only in the call in progress. The default came back with the next call.
- **Fixed:** hanging up on a start that was still waiting for an earlier start to let go kept the app's call slot taken: every later `startSession`, in any `Conversation`, failed with `IllegalStateException` until the process ended.
- **Fixed:** a `startSession` block that threw kept the call slot taken. `close()` now always gives the slot up, also when its hangup fails.
- **Fixed:** `mode` and `isSpeaking` kept the agent's last state after a call ended. They go back to `LISTENING`, with a `ModeChange` event, when a call ends or a start fails.
- **Fixed:** `endReason` was set just after `status` became `ENDED`, so a collector of `status` could read `null`. It is now set first.
- **Fixed:** an audio frame listener that failed with an `Error` rather than an exception (`TODO()`, an `AssertionError`, a native library that could not be loaded) crashed the app. It is now handled like an exception: reported once in the log, and the call goes on.
- **Fixed:** an agent that began to think and then went back to listening without a reply, having dropped the turn, left `mode` at `THINKING` until it next spoke. `mode` now goes back to `LISTENING`.
- **Fixed:** a call whose connection was being restored as it finished connecting emitted no `Connect` event and never gave up on an agent that did not join, so it could wait forever. Both now happen once the connection is back. A connection restored while the call connected also read `CONNECTED` too early, before the microphone was published. It now reads `CONNECTING` until the call has finished connecting.
- **Fixed:** on a phone whose clock was set several minutes ahead, every start failed with `SESSION_EXPIRED`, also with a session token that had just been made. A public agent's token, which the server has just made, is no longer checked against the phone's clock. A token passed in by the app is checked against the time Android had from the network, on Android 13 and later, and against the phone's clock before that.
- **Fixed:** a mute made while a call was starting was dropped, and the call captured and sent the microphone anyway. `setMicMuted` now works while a call starts, and a call muted then captures nothing until it is unmuted. `micMuted` shows the change at once.
- **Fixed:** a message sent with `sendUserMessage` while a call was starting was dropped. It is now held until the agent is ready, like one sent once the call has connected.
- **Fixed:** `startSession` while a call was being hung up returned that call's ID, and the call then ended. It now starts the next call, which waits for the call before to leave the room.
- **Fixed:** what was asked of a call while it was being hung up still reached it. A message or an interrupt was sent after the goodbye, and a client tool the agent called then ran and sent its result. Nothing more is sent to a call being hung up, and no client tool runs.
- **Fixed:** a failure in work the SDK runs in the background could crash the app. It is logged instead.

## 1.0.0

The first stable release. The library is the same as 0.1.0.

## 0.1.0

The first release. A headless SDK: `Conversation` with `StateFlow` state and an event flow, session tokens from a backend or a public agent, client tools, a helper for the microphone permission, audio routing (`auto`, `speaker`, `earpiece`), and a foreground service that keeps the microphone running in the background.
