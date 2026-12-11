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

/** What an interpreter store's guest heap holds, or 0 where the host cannot measure it. */
internal expect fun interpretedHeapBytes(store: Store): Long

/** The Wasm GC objects of a compiled store, which live on the host's own heap. */
internal interface CompiledHeap {
	/** Whether the objects the module can still reach hold more than [bytes]. */
	fun holdsMoreThan(bytes: Long): Boolean

	/** Whether the module allocated past its cap since chasm last measured what it reaches, garbage included. */
	val overdrawn: Boolean
}

/** [store]'s compiled heap, or null where the host cannot measure it. */
internal expect fun compiledHeap(store: Store): CompiledHeap?

/**
 * Runs [block], a call into compiled code, calling [stop] from another thread if the host's heap fills while
 * [overdrawn]. chasm checks a compiled module's GC heap only as a call enters and returns, so a call that
 * keeps allocating could otherwise run the whole app out of memory.
 */
internal expect fun <T> guardingHostHeap(overdrawn: () -> Boolean, stop: () -> Unit, block: () -> T): T
