package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.embedding.shapes.Store

/** The host's own heap limit, or null where it has none to speak of. */
internal expect val hostHeapBytes: Long?

/** [maxBytes], or the host's heap divided by [share] if that is less. */
internal fun hostHeapShare(maxBytes: Long, share: Int): Long = minOf(maxBytes, (hostHeapBytes ?: Long.MAX_VALUE) / share)

/**
 * Whether this is the host running out of memory, which a plugin can cause and so must not end the app.
 * Common code cannot name the error.
 */
internal expect fun Throwable.isOutOfMemory(): Boolean

/**
 * What an interpreter store's guest heap holds, or 0 where the host cannot measure it. Compiled modules
 * keep their objects on the host's own heap, which collects them.
 */
internal expect fun interpretedHeapBytes(store: Store): Long
