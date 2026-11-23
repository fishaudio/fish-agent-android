package com.fishaudio.agent

import com.fishaudio.agent.internal.SDK_VERSION

/** Information about this build of the Fish Agent SDK. */
public object FishAgentSdk {
    /**
     * The version of the SDK the app is running with, for example `"0.1.0"`.
     *
     * Not a `const`: a constant would be copied into the app when the app is
     * compiled, and keep saying the old version after the SDK is upgraded
     * underneath it.
     */
    @JvmStatic
    public val VERSION: String get() = SDK_VERSION
}
