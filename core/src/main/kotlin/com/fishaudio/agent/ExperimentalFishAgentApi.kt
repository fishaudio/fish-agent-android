package com.fishaudio.agent

/**
 * Marks API that is not settled. It may change or be removed in a minor
 * release, which the rest of the API does not do. Code that uses it says so
 * with `@OptIn(ExperimentalFishAgentApi::class)`.
 */
@RequiresOptIn(
    message = "This Fish Agent API is experimental. It may change or be removed in a minor release.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.TYPEALIAS,
)
@MustBeDocumented
public annotation class ExperimentalFishAgentApi
