# Changelog

## Unreleased

- **A fallback client tool.** `SessionOptions { fallbackClientTool = … }` and `Conversation.registerFallbackClientTool(handler)` set one tool that answers every call to a tool with no handler of its own. The tool's name is in `ClientToolContext.toolName`. Without a fallback, such a call fails as before.
- **`Conversation.unregisterClientTool(name)`** removes a tool, for the current call and every later one.
- **Fixed:** a tool registered with `registerClientTool` while a call was still starting was not used in that call.
- **Fixed:** a tool registered with `registerClientTool` under the name of a tool in the conversation's default options replaced it only in the call in progress. The default came back with the next call.

## 1.0.0

The first stable release. The library is the same as 0.1.0.

## 0.1.0

The first release. A headless SDK: `Conversation` with `StateFlow` state and an event flow, session tokens from a backend or a public agent, client tools, a helper for the microphone permission, audio routing (`auto`, `speaker`, `earpiece`), and a foreground service that keeps the microphone running in the background.
