# Client tools

> Part of the [Android SDK guide](android.md). Like the guide, this page follows `main`.

A tool is a suspending function from the arguments to a result:

```kotlin
val conversation = Conversation(
    context,
    defaults = SessionOptions {
        clientTools = mapOf(
            "get_cart" to ClientToolHandler { params, _ ->
                mapOf("items" to cart.items.size, "total" to cart.total)
            },
        )
    },
)
```

Arguments and results are plain Kotlin values: `Map<String, Any?>`, `List<Any?>`, `String`, `Boolean`, `Long` or `Double`, and `null`. Returning `null` sends no result. Throwing reports a failure to the agent. The timeout and size rules are the ones in [Client tools](https://docs.fish.audio/agents/build/client-tools#what-the-agent-receives).

A tool can be added and removed later. Both apply to the current call, also one that is still starting, and to every later one:

```kotlin
conversation.registerClientTool("get_cart") { _, _ -> cart.items.size }
conversation.unregisterClientTool("get_cart")
```

A call that is already running when its tool is removed still sends its result. Tools passed to one call, `startSession(auth) { clientTools = … }`, are added to the conversation's tools for that call and win over a tool of the same name.

## A fallback tool

A fallback tool answers every call to a tool that has no handler of its own. Use it when the tools are only known at run time, for example when your backend decides them:

```kotlin
SessionOptions {
    fallbackClientTool = ClientToolHandler { params, tool ->
        toolRouter.run(tool.toolName, params)
    }
}
```

`conversation.setFallbackClientTool(handler)` sets it later, and `null` removes it. One call can have its own, or none: `startSession(auth) { fallbackClientTool = null }`.

A tool with a handler of its own never reaches the fallback. The fallback follows the rules of any tool: it runs on the main thread, it gets the same time, what it returns is the result, and throwing reports a failure.

Without a fallback, a call to a tool with no handler fails. The agent is told that the tool is not registered, and an `Error` event with the code `tool_failed` is emitted.
