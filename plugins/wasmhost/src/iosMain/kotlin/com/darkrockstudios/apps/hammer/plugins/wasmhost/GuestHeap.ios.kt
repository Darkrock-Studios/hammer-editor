package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.embedding.shapes.Store

// Kotlin/Native has no heap limit to read, so caps scaled to the host's heap take their fixed maximum here.
internal actual val hostHeapBytes: Long? = null

// Kotlin/Native throws this only for some failed allocations, such as an array too large; most abort the process.
internal actual fun Throwable.isOutOfMemory(): Boolean = this is OutOfMemoryError

internal actual fun interpretedHeapBytes(store: Store): Long = 0

// chasm only interprets here.
internal actual fun compiledHeap(store: Store): CompiledHeap? = null

internal actual fun <T> guardingHostHeap(overdrawn: () -> Boolean, stop: () -> Unit, block: () -> T): T = block()
