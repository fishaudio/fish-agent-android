# The call's audio

> Part of the [Android SDK guide](android.md). Like the guide, this page follows `main`.

What an app can read and set about the sound of a call. The members themselves are listed under [`Conversation`](conversation.md).

## Audio levels

`outputLevel` follows how loud the agent's voice is, for a waveform or an orb, and `inputLevel` how loud the microphone is, to show the user that they are heard. A level is the RMS of the audio over the last 30 ms, measured on the phone: silence reads 0 and a full-scale sine wave 0.71. Speech stays far below full scale, so a meter usually magnifies the value. A level is measured only while its flow is collected, and it then changes about 30 times a second. It is 0 when nobody collects it (reading `value` alone always gives 0), while its side is silent and when there is no call. Collect it only while the meter is on screen:

```kotlin
lifecycleScope.launch {
    repeatOnLifecycle(Lifecycle.State.STARTED) {
        conversation.outputLevel.collect { level -> orb.scaleX = 1f + level; orb.scaleY = 1f + level }
    }
}
```

`inputLevel` is measured on the audio as the phone captures it: after the phone's own processing, and before WebRTC's echo canceller, noise suppression and gain control. So it is not exactly what the agent hears. Where the phone's own echo canceller is not in use (with `EchoCancellationMode.SOFTWARE`, before Android 10, and on phones without one), the agent's voice coming out of the loudspeaker shows in it. It is 0 while the microphone is muted, and during a call started without the microphone until the first unmute.

## The agent's volume

`setOutputVolume(volume)` sets how loud the agent plays, from 0 (silent) to 1 (as its audio arrives, the default), for a volume slider of your own. A value outside that range is brought into it, and `outputVolume` has the new value when the call returns. It applies to the call in progress and to every later call of the conversation; set before a call, it is that call's volume from its first sound. It is a gain on the agent's audio in this conversation's calls and nothing else: the phone's volume setting and other apps' audio stay as they are, and the phone's volume buttons work on top of it. `outputLevel` is measured before the gain, so a meter keeps moving when the agent is turned down.

## Where the agent plays

`setAudioOutput(route)` asks for a route, and `audioOutput` is the route that was asked for. `AUTO`, the default, plays on a connected Bluetooth headset, otherwise on a wired one, otherwise on the loudspeaker, and connecting or removing a headset during a call moves the call. `SPEAKER` is the loudspeaker, even with a headset connected. `EARPIECE` is the phone's receiver. `WIRED_HEADSET` is a headset on a cable or by USB. `BLUETOOTH` is a Bluetooth headset, and on Android 12 and later also a Bluetooth hearing aid. A route is a type of place, not one device: with two Bluetooth headsets connected, Android chooses between them. On Android 7 to 11 a Bluetooth headset has 5 seconds to take the call; when it does not, the call plays on the next route. It stays in `availableAudioOutputs`, and asking for it again gives it another 5 seconds. A headset whose voice link drops during a call is asked for again and has the same 5 seconds.

### Where it plays right now

`activeAudioOutput` is the route the call plays on, and `availableAudioOutputs` the routes it can play on, in the order `AUTO` prefers them. Both are about the call in progress: without a call the first is `null` and the second is empty. A headset is in `availableAudioOutputs` while it is connected. `EARPIECE` is in it on a phone that has one, and not while a wired headset is plugged in, since a call then plays on the headset, as a phone call does. Each change of either is one `ConversationEvent.AudioOutputChange` with both values, so a headset that is connected or removed during a call is one event.

```kotlin
// A picker: the route in use, AUTO, and what the call can play on.
combine(conversation.activeAudioOutput, conversation.availableAudioOutputs) { active, available ->
    showRoutes(playingOn = active, choices = listOf(AudioOutputRoute.AUTO) + available)
}.collect()
```

During a call, `setAudioOutput` takes `AUTO` and the routes in `availableAudioOutputs`. Asked for another, it changes nothing: `audioOutput` and `activeAudioOutput` stay as they are, and `events` has an `Error` with the code `DEVICE_CHANGE_FAILED`. Without a call it takes any route, for the next call. A call that starts with a route the phone does not have at that moment, a headset that is not connected for one, plays where it can, and moves to the route that was asked for when it comes. The same happens when the route a call was asked onto goes away: `audioOutput` keeps the request, and `activeAudioOutput` says where the call plays instead.

For the length of a call the phone is in communication mode and the call holds audio focus. When the call ends, the audio mode is put back and Android chooses the route again. Leave them alone during a call: the audio mode and the route of call audio belong to the call until it ends. The route is the communication device on Android 12 and later, and the speakerphone switch and the Bluetooth voice link (SCO) on Android 7 to 11.

## Echo cancellation

On a loudspeaker, the microphone picks up the agent's voice. An echo canceller takes it out again, so the agent does not hear itself. Which one a call uses is `ConversationOptions.echoCancellation`, an `EchoCancellationMode`:

| Mode | |
|---|---|
| `AUTO` (default) | The phone's own echo canceller on Android 10 and later when the phone has one, and WebRTC's software echo canceller otherwise. |
| `SOFTWARE` | WebRTC's software echo canceller on every phone. The phone's own is not put on the microphone. |

```kotlin
val conversation = Conversation(
    context,
    options = ConversationOptions { echoCancellation = EchoCancellationMode.SOFTWARE },
)
```

Use `SOFTWARE` when users of some phones report that the agent cuts itself off or answers its own words, mostly on the loudspeaker. The phone's echo canceller is then letting the agent's voice through, and the agent takes it for the user speaking. Phones differ in how good theirs is, so keep `AUTO` until you see the problem: the software canceller uses some more CPU during a call. An app can choose by phone model, since the mode is set when the `Conversation` is created.

The mode is read each time a call starts, and it is the same for every call of the conversation. A call in progress keeps the mode it started with. To use another one, create another `Conversation`. Noise suppression is the same in both modes.

`EchoCancellationMode` is a class with constants, not an enum, like `AudioOutputRoute`: compare with the constants and keep an `else` branch.

## Speech into a muted microphone

People forget that they are muted and go on talking. With `mutedSpeechDetection` on, the SDK tells you when that happens, so that your app can say "you are muted":

```kotlin
val conversation = Conversation(
    context,
    options = ConversationOptions { mutedSpeechDetection = true },
)

conversation.events.collect { event ->
    if (event is ConversationEvent.MutedSpeech) showMutedHint()
}
```

`MutedSpeech` is emitted when the muted microphone picks up sound above a fixed loudness (-35 dB of full scale) for 40 ms, and then at most once every 3 seconds, so a user who goes on talking gives you one event every 3 seconds: show the hint for a few seconds each time. `level` is how loud the sound was, on the scale of `inputLevel`. The SDK compares loudness; it does not recognise speech, so a slammed door or loud music near the phone also counts. The loudness and the timing cannot be changed. All of this happens on the phone, and the audio goes nowhere. A microphone that has not been captured yet, in a call started without it or muted before it connected, is not listened to until it is first unmuted.

The option is off by default because it changes how mute works:

| `mutedSpeechDetection` | How a call is muted | What the agent's side receives |
|---|---|---|
| `false` (default) | The microphone's track is muted. | A muted microphone. |
| `true` | The microphone stays on in the call, and the SDK replaces its audio with silence before it is encoded. | A microphone that is on and silent. |

In both, nothing the user says while muted leaves the phone, `micMuted` is what your app chose, and `inputLevel` reads 0 while muted. With the option on, the SDK has to hear the microphone to do its work, so the phone goes on capturing it while muted. Unmuting brings the audio back with the next 10 ms of capture. A call started without the microphone (`microphone = false`) captures nothing until the first unmute, so nothing is detected before that.

The option is the same for every call of the conversation. To change it, create another `Conversation`.

## Hold

When another app takes the audio for a while, an incoming phone call for one, the call is put on hold instead of talking over it. The microphone is muted for the agent, the agent is silent, and what it was saying is interrupted. The connection is kept. When Android gives the audio back, the call resumes by itself.

```kotlin
conversation.onHold.collect { held -> holdBanner.isVisible = held }
```

`onHold` is the state, and `events` has a `ConversationEvent.HoldChange` for each start and end of a hold. There is nothing to call to start or end one.

- **`micMuted` and `outputVolume` stay the app's own.** A hold changes neither. `setMicMuted` and `setOutputVolume` during a hold are kept, and apply when the call resumes.
- **A call is held only while Android has promised to give the audio back.** That is how Android reports a phone call or a voice message being recorded. An app that takes the audio for good, a music player that starts for one, does not hold the call: the call goes on beside it, and after that it does not have the audio focus anymore, so a phone call later in the same call does not hold it either. Audio that only asks others to play lower, a navigation prompt for one, does not hold the call.
- **A call started during a phone call starts held** on Android 8 and later, and resumes when the phone call ends. The agent's greeting is interrupted like anything it was saying when a hold began, so nobody has spoken when the call resumes. Android 7 refuses the audio outright there, and the call runs beside the phone call.
- **The phone's audio is the other app's for that time.** While a call waits for the audio, the SDK changes neither the audio mode nor the route, nor the phone's own microphone mute. `setAudioOutput` is kept and a headset that is connected is in `availableAudioOutputs`, and the call moves when it has the audio again. A call that started held has no `activeAudioOutput` until then. A call that ends during that time takes back its own requests and leaves the mute and the loudspeaker as the other app has them, a phone call for one. This does not depend on `holdOnAudioFocusLoss`.
- **The agent does not know about a hold.** The SDK sends it nothing while the call is held, so an agent that hangs up after a time of silence does so on a held call too. An agent made in the console hangs up after 60 seconds of silence unless that setting is changed, so a phone call of more than a minute ends the call with the agent. Raise the agent's silence hangup to allow longer holds.
- **The microphone's frame listener is not called during a hold**, as while muted, `inputLevel` is 0 and `MutedSpeech` is not emitted.

To let a call take no notice of other apps' audio, as before 1.2.0:

```kotlin
ConversationOptions { holdOnAudioFocusLoss = false }
```

## The call's audio as PCM

To record a call, draw a waveform from the samples or analyse the audio, set a listener for the agent's audio, the microphone's, or both:

```kotlin
conversation.setAgentAudioFrameListener { frame ->
    // On an audio thread: copy the samples and return.
    val samples = ByteArray(frame.buffer.remaining())
    frame.buffer.get(samples)
    recorder.offer(samples, frame.sampleRate, frame.channelCount)
}
conversation.setMicrophoneAudioFrameListener(microphoneRecorder)
```

An `AudioFrame` is a short piece of audio, 10 ms as a rule. `buffer` holds 16-bit signed PCM, little-endian, from its position to its limit, with the channels interleaved; it is read-only. `sampleRate` and `channelCount` say how to read it, and `sampleCount` is the number of samples per channel. Read the format from each frame: it is not the same for the two sides, and it can change between calls. `AudioFrame` and `AudioFrameListener` are in the package `com.fishaudio.agent.audio`.

**The listener runs on an audio thread**, about 100 times a second, and the call's audio waits for it to return. So it must be quick: no file or network access, no waiting for a lock, no work on the samples. Copy them, as above, and do the rest on a thread of your own. A slow listener is heard: as glitches in the agent's voice, or by the agent as glitches in the user's. The frame and its buffer are valid only until the listener returns, since the memory is used again for the audio that follows.

Each side has one listener, and `null` removes it. A listener can be set at any time, also before the first call, and it stays for every later call. Once the setter has returned, the listener it replaced is not called again, and no listener is called after `endSession` has returned, until the next call. Called from another thread while a listener is at work, the setter waits for it to return. A listener that throws does not end the call: the failure is logged once, under the tag `FishAgent`, and the listener goes on being called. While no listener is set, the SDK does not touch the audio at all.

What each side delivers:

- **The agent's** frames are its voice as it arrives, before `outputVolume` is applied.
- **The microphone's** frames are the audio as the phone captures it, as for `inputLevel`: after the phone's own processing, and before WebRTC's echo canceller, noise suppression and gain control. The listener is not called while the microphone is muted, nor during a call started without the microphone until the first unmute.

Frames carry no timestamps. To record both sides into one file, line them up by when they arrive.
