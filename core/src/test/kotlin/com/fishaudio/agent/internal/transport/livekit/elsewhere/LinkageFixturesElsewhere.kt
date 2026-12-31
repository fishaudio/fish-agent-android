package com.fishaudio.agent.internal.transport.livekit.elsewhere

import com.fishaudio.agent.internal.transport.livekit.Library
import com.fishaudio.agent.internal.transport.livekit.LibraryBase

// For LinkageTest. Code compiled against the library from another package, as
// the SDK is to LiveKit: what the library keeps to its own package is not for it.

internal class CompiledElsewhere {
    fun call(library: Library): Int {
        library.inherited()
        library.field = 2
        return library.method(1)
    }
}

/** Extends a class of the library, and so may use what that class keeps to the classes extending it. */
internal class ExtendsLibrary : LibraryBase() {
    fun call() = super.inherited()
}
