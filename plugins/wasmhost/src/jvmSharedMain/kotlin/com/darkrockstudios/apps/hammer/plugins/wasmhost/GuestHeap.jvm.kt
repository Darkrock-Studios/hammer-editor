package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.InternalChasmApi
import io.github.charlietap.chasm.embedding.shapes.Store
import io.github.charlietap.chasm.embedding.shapes._engine

internal actual val hostHeapBytes: Long? = Runtime.getRuntime().maxMemory().takeIf { it != Long.MAX_VALUE }

internal actual fun Throwable.isOutOfMemory(): Boolean = this is OutOfMemoryError

// chasm exposes no measure of the interpreter's heap: its engine keeps it, inside the runtime store, in a private field.
@OptIn(InternalChasmApi::class)
internal actual fun interpretedHeapBytes(store: Store): Long {
	val engine = store._engine()
	val field = engine.javaClass.declaredFields.firstOrNull { it.name == "storeRuntime" } ?: return 0
	field.isAccessible = true
	val runtimeStore = field.get(engine).let { it.javaClass.getMethod("getStore").invoke(it) }
	val heap = runtimeStore.javaClass.getMethod("getHeap").invoke(runtimeStore)
	return heap.javaClass.getMethod("getAllocatedBytes").invoke(heap) as Long
}
