package com.fishaudio.agent

/**
 * Marks the builders of the options. Inside a nested block, an option of the
 * outer block cannot be set by its bare name, so a line in the wrong block is
 * an error and not a silent change to the outer options.
 */
@DslMarker
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
public annotation class FishAgentDsl
