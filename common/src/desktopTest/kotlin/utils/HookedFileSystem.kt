package utils

import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSource
import okio.Path
import okio.Source
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Records reads and moves of [target] and runs hooks inside them, so a test can hold a read open or
 * pause a move mid-flight.
 */
class HookedFileSystem(delegate: FileSystem, private val target: Path) : ForwardingFileSystem(delegate) {
	val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
	var whileReading: () -> Unit = {}
	var beforeMove: () -> Unit = {}

	override fun source(file: Path): Source {
		val source = super.source(file)
		if (file != target) return source
		events += READ_OPENED
		whileReading()
		return object : ForwardingSource(source) {
			override fun close() {
				events += READ_CLOSED
				super.close()
			}
		}
	}

	override fun atomicMove(source: Path, target: Path) {
		if (target != this.target) return super.atomicMove(source, target)
		events += MOVE_STARTED
		beforeMove()
		super.atomicMove(source, target)
		events += MOVE_FINISHED
	}

	companion object {
		const val READ_OPENED = "read opened"
		const val READ_CLOSED = "read closed"
		const val MOVE_STARTED = "move started"
		const val MOVE_FINISHED = "move finished"
	}
}

/** A call running on its own thread, held inside a [HookedFileSystem] hook until [finish]. */
class PausedCall<T>(
	private val thread: Thread,
	private val release: CountDownLatch,
	private val outcome: AtomicReference<Result<T>>,
) {
	fun finish(): T {
		release.countDown()
		thread.join(PAUSE_TIMEOUT_MS)
		return checkNotNull(outcome.get()) { "Timed out" }.getOrThrow()
	}
}

/**
 * Runs [call] on a new thread, which blocking file IO needs, and returns once that thread is inside
 * the hook passed to [install]. The IO dispatcher must run in place for the call to reach it.
 */
fun <T> pauseInside(install: (hook: () -> Unit) -> Unit, call: suspend () -> T): PausedCall<T> {
	val entered = CountDownLatch(1)
	val release = CountDownLatch(1)
	val outcome = AtomicReference<Result<T>>()
	val worker = thread(start = false) { outcome.set(runCatching { runBlocking { call() } }) }
	install {
		if (Thread.currentThread() === worker) {
			entered.countDown()
			release.awaitOrFail()
		}
	}
	worker.start()
	entered.awaitOrFail()
	return PausedCall(worker, release, outcome)
}

/** Holds the first caller of [hook], on whatever thread, until [release]. */
class Gate {
	private val used = AtomicBoolean(false)
	private val entered = CountDownLatch(1)
	private val released = CountDownLatch(1)

	val hook: () -> Unit = {
		if (used.compareAndSet(false, true)) {
			entered.countDown()
			released.awaitOrFail()
		}
	}

	fun awaitEntered() = entered.awaitOrFail()

	fun release() = released.countDown()
}

/** A blocking call running on its own thread, for calls that would block the test's thread. */
class ThreadedCall<T>(call: () -> T) {
	private val outcome = AtomicReference<Result<T>>()
	private val worker = thread { outcome.set(runCatching { call() }) }

	/**
	 * Returns once the call has finished or is parked, as it is while waiting for a lock. The call
	 * must not suspend, or a parked `runBlocking` would read as waiting on a lock.
	 */
	fun awaitFinishedOrParked() {
		val deadline = System.currentTimeMillis() + PAUSE_TIMEOUT_MS
		while (worker.state != Thread.State.TERMINATED && worker.state != Thread.State.WAITING) {
			check(System.currentTimeMillis() < deadline) { "Timed out" }
			Thread.sleep(1)
		}
	}

	fun result(): T {
		worker.join(PAUSE_TIMEOUT_MS)
		return checkNotNull(outcome.get()) { "Timed out" }.getOrThrow()
	}
}

private fun CountDownLatch.awaitOrFail() = check(await(PAUSE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) { "Timed out" }

private const val PAUSE_TIMEOUT_MS = 5_000L
