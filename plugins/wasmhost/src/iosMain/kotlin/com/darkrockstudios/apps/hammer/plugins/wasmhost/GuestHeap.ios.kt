package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.config.StoreConfig
import io.github.charlietap.chasm.embedding.shapes.Store
import io.github.charlietap.chasm.gc.GarbageCollectedHeap
import platform.Foundation.NSProcessInfo

/**
 * What plugins are budgeted here, as Kotlin/Native has no heap limit to read. iOS kills an app using about
 * half of a device's memory, and running out cannot be caught, so this is half of that again. It comes from
 * the device rather than from what is free now, so a plugin accepted once is accepted at every launch.
 */
internal actual val hostHeapBytes: Long = (NSProcessInfo.processInfo.physicalMemory / DEVICE_MEMORY_SHARE).toLong()

private const val DEVICE_MEMORY_SHARE = 4uL

// Kotlin/Native throws this only for some failed allocations, such as an array too large; most abort the process.
internal actual fun Throwable.isOutOfMemory(): Boolean = this is OutOfMemoryError

// chasm offers no public way to build a store around a heap, and native code cannot reach the
// internal constructors the JVM does, so chasm keeps a plugin's guest heap here.
internal actual fun storeWith(heap: GarbageCollectedHeap, config: StoreConfig): Store? = null
