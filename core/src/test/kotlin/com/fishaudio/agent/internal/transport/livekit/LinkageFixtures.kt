@file:JvmName("LibraryFunctions")

package com.fishaudio.agent.internal.transport.livekit

// For LinkageTest. The classes named Library… stand for a library: the test
// takes members out of them, or adds some, the way a newer release would.

fun libraryHelper() = Unit

internal open class LibraryBase {
    fun inherited() = Unit
}

internal class Library : LibraryBase() {
    @JvmField var field = 0

    fun method(value: Int) = value
}

internal interface LibraryListener {
    fun onEvent(value: Int)
}

internal fun interface LibrarySink {
    fun onData(value: Int)
}

/** Stands for the code that was compiled against the library. */
internal class CompiledAgainstLibrary {
    fun call(library: Library): Int {
        library.inherited()
        library.field = 2
        libraryHelper()
        return library.method(1)
    }

    fun listener(): LibraryListener = object : LibraryListener {
        override fun onEvent(value: Int) = Unit
    }

    fun sink(): LibrarySink = LibrarySink { }
}
