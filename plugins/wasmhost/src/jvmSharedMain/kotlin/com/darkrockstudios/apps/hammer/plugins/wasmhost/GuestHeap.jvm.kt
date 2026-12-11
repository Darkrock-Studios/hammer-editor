package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.aakira.napier.Napier
import io.github.charlietap.chasm.InternalChasmApi
import io.github.charlietap.chasm.embedding.shapes.Store
import io.github.charlietap.chasm.embedding.shapes._engine
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

internal actual val hostHeapBytes: Long? = Runtime.getRuntime().maxMemory().takeIf { it != Long.MAX_VALUE }

internal actual fun Throwable.isOutOfMemory(): Boolean = this is OutOfMemoryError

// chasm exposes no measure of a store's guest heap, so these read its private state, which keep-rules.pro
// keeps through shrinking. Should a chasm update move it, the heap reads as empty rather than failing calls.

@OptIn(InternalChasmApi::class)
internal actual fun interpretedHeapBytes(store: Store): Long = reflected {
	val runtimeStore = store._engine().field("storeRuntime").call("getStore")
	runtimeStore.call("getHeap").call("getAllocatedBytes") as Long
} ?: 0

@OptIn(InternalChasmApi::class)
internal actual fun compiledHeap(store: Store): CompiledHeap? = reflected { ManagedHeap(store._engine()) }

private class ManagedHeap(engine: Any) : CompiledHeap {
	private val meter = engine.field("runtime").let { it.javaClass.getField("allocation").get(it) }
	private val remaining: Field = meter.javaClass.getField("remaining")
	private val heapLimit = engine.field("managedStore").call("getHeapLimit")
	private val limit = heapLimit.javaClass.getDeclaredField("limit").apply { isAccessible = true }.getLong(heapLimit)
	private val remeasure: Method = heapLimit.javaClass
		.getDeclaredMethod("remeasure", Array<Any?>::class.java, IntArray::class.java, Any::class.java)
		.apply { isAccessible = true }

	// What the module reached when chasm last measured it, plus all it allocated since.
	private fun upperBound(): Long = limit - remaining.getLong(meter)

	override val overdrawn: Boolean get() = remaining.getLong(meter) < 0

	override fun holdsMoreThan(bytes: Long): Boolean {
		if (upperBound() <= bytes) return false
		// Walks what the module reaches, and sets the meter from it.
		reflected { remeasure.invoke(heapLimit, emptyArray<Any?>(), IntArray(0), null) }
		return upperBound() > bytes
	}
}

private inline fun <T> reflected(block: () -> T): T? = try {
	block()
} catch (_: ReflectiveOperationException) {
	null
} catch (_: RuntimeException) {
	null
}

private fun Any.field(name: String): Any = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)

private fun Any.call(name: String): Any = javaClass.getMethod(name).invoke(this)

internal actual fun <T> guardingHostHeap(overdrawn: () -> Boolean, stop: () -> Unit, block: () -> T): T {
	val watch = HostHeapGuard.Watch(overdrawn, stop)
	HostHeapGuard.watch(watch)
	try {
		return block()
	} finally {
		HostHeapGuard.unwatch(watch)
	}
}

/**
 * Watches the host's heap while compiled calls run. Once it is nearly full, and still well filled after
 * collecting, calls whose modules have allocated past their caps are stopped.
 */
private object HostHeapGuard {
	private const val POLL_MILLIS = 10L

	// Between the two, a module must allocate a tenth of the heap to bring on another forced collection.
	private const val COLLECT_ABOVE = 0.85
	private const val STOP_ABOVE = 0.75

	class Watch(val overdrawn: () -> Boolean, val stop: () -> Unit)

	private val watches = ConcurrentHashMap.newKeySet<Watch>()
	private val lock = Object()
	private val poller by lazy { thread(isDaemon = true, name = "plugin-heap-guard") { poll() } }

	fun watch(watch: Watch) {
		watches += watch
		poller
		synchronized(lock) { lock.notifyAll() }
	}

	fun unwatch(watch: Watch) {
		watches -= watch
	}

	private fun poll() {
		while (true) {
			synchronized(lock) { while (watches.isEmpty()) lock.wait() }
			runCatching { check() }.onFailure { Napier.w(it) { "Plugin heap check failed" } }
			Thread.sleep(POLL_MILLIS)
		}
	}

	// Allocates nothing on the way to a stop, as the heap may have no room left.
	private fun check() {
		val runtime = Runtime.getRuntime()
		if (!runtime.filledPast(COLLECT_ABOVE) || watches.none { it.overdrawn() }) return
		// Much of what fills the heap may be garbage, which does not make a module a hoarder.
		runtime.gc()
		if (!runtime.filledPast(STOP_ABOVE)) return
		for (watch in watches) if (watch.overdrawn()) watch.stop()
	}

	private fun Runtime.filledPast(share: Double): Boolean {
		val max = maxMemory().takeIf { it != Long.MAX_VALUE } ?: return false
		return totalMemory() - freeMemory() > max * share
	}
}
