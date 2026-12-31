# Background calls

> Part of the [Android SDK guide](android.md). Like the guide, this page follows `main`.

During a call with the microphone on, the SDK runs a foreground service with an ongoing notification. Without it, Android 14 and later silence the app's microphone as soon as it leaves the foreground, and the agent hears nothing.

- The service starts with the call and stops when the call ends, from either side.
- A call started with `microphone = false` runs no service. The service starts on the first unmute. (The React Native SDK does not do this yet.)
- Change the notification with `ConversationOptions { callNotification = CallNotification { title = "…"; text = "…"; smallIcon = R.drawable.ic_call; channelName = "…" } }`. Set it to `null` to run no service at all.
- Give it a `smallIcon`: a flat, one-colour drawable. Without one the app's launcher icon is used, which Android usually shows as a plain square. `channelName` is what the user sees in the system's notification settings; translate it.
- The notification is only visible if the app holds `POST_NOTIFICATIONS` (Android 13 and later). The service works either way. Asking for that permission is up to the app.
- Google Play asks apps that declare a microphone foreground service to describe its use in the Play Console.
