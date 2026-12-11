package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.config.Bytes
import io.github.charlietap.chasm.config.CpuLimits
import io.github.charlietap.chasm.config.Limits
import io.github.charlietap.chasm.config.MemoryLimits
import io.github.charlietap.chasm.config.RuntimeConfig

import io.github.charlietap.chasm.config.fuel
import io.github.charlietap.chasm.config.pages
import io.github.charlietap.chasm.embedding.addFuel
import io.github.charlietap.chasm.embedding.dsl.FunctionTypeBuilder
import io.github.charlietap.chasm.embedding.dsl.ValueTypeListBuilder
import io.github.charlietap.chasm.embedding.error.ExecutionError
import io.github.charlietap.chasm.embedding.error.TrapReason
import io.github.charlietap.chasm.embedding.function
import io.github.charlietap.chasm.embedding.instance
import io.github.charlietap.chasm.embedding.interrupt as interruptStore
import io.github.charlietap.chasm.embedding.invoke
import io.github.charlietap.chasm.embedding.module
import io.github.charlietap.chasm.embedding.remainingFuel
import io.github.charlietap.chasm.embedding.resetFuel
import io.github.charlietap.chasm.embedding.shapes.ChasmResult
import io.github.charlietap.chasm.embedding.shapes.Import
import io.github.charlietap.chasm.embedding.shapes.Instance
import io.github.charlietap.chasm.embedding.shapes.Module
import io.github.charlietap.chasm.embedding.shapes.Store
import io.github.charlietap.chasm.embedding.store as interpreterStore
import io.github.charlietap.chasm.embedding.value.NumberValue
import io.github.charlietap.chasm.host.HostFunction
import io.github.charlietap.chasm.host.HostFunctionException
import io.github.charlietap.chasm.host.HostModuleInstance
import io.github.charlietap.chasm.host.HostParameters
import io.github.charlietap.chasm.host.HostReferenceStack
import io.github.charlietap.chasm.host.HostResources
import io.github.charlietap.chasm.host.HostResults
import io.github.charlietap.chasm.host.HostStack
import io.github.charlietap.chasm.host.readI32
import io.github.charlietap.chasm.host.withMemory
import io.github.charlietap.chasm.host.writeI32
import io.github.charlietap.chasm.host.writeI64
import io.github.charlietap.chasm.host.writeI8
import io.github.charlietap.chasm.type.FunctionType
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * One instance of an Extism-convention plugin on chasm. Not thread-safe: calls run one at a time, and
 * only [interrupt] may be called from another thread.
 *
 * Plugins may import only what the host lists here plus [userFunctions]; anything else, such as a
 * WASI file or socket import, fails the load. HTTP goes through [http]; without one, an HTTP import fails the call.
 *
 * What a plugin can make the host hold is capped: each linear memory at [maxMemoryPages] and table at
 * [maxTableElements], whatever maximum the module declares, its kernel at [maxKernelBytes], its guest heap
 * at [maxGuestHeapBytes], both lower on a small host heap, a call's stack at [maxStackBytes], and its
 * variables and log output at fixed sizes.
 *
 * With a [compiler], by default chasm's own where it has one (Android and the desktop JVM), the module is
 * compiled to the platform's own code, and interpreted when the compiler refuses it; [compiled] says which.
 */
class ExtismPlugin(
	/**
	 * The module's bytes, asked for once, inside the constructor: held only by chasm's decoded module, they
	 * can be collected once the module has started, which matters for a large module.
	 */
	loadWasm: () -> ByteArray,
	userFunctions: List<UserFunction> = emptyList(),
	private val config: Map<String, String> = emptyMap(),
	private val log: (level: LogLevel, message: String) -> Unit = { _, _ -> },
	private val maxMemoryPages: Int = DEFAULT_MAX_MEMORY_PAGES,
	private val maxTableElements: Int = DEFAULT_MAX_TABLE_ELEMENTS,
	private val maxGuestHeapBytes: Long = DEFAULT_MAX_GUEST_HEAP_BYTES,
	/** Sends `http_request`s, deciding for itself which it allows. */
	private val http: PluginHttp? = null,
	maxKernelBytes: Long = DEFAULT_MAX_KERNEL_BYTES,
	maxStackBytes: Long? = DEFAULT_MAX_STACK_BYTES,
	compiler: ModuleCompiler? = platformCompiler(),
) {
	constructor(
		wasm: ByteArray,
		userFunctions: List<UserFunction> = emptyList(),
		config: Map<String, String> = emptyMap(),
		log: (level: LogLevel, message: String) -> Unit = { _, _ -> },
		maxMemoryPages: Int = DEFAULT_MAX_MEMORY_PAGES,
		maxTableElements: Int = DEFAULT_MAX_TABLE_ELEMENTS,
		maxGuestHeapBytes: Long = DEFAULT_MAX_GUEST_HEAP_BYTES,
		http: PluginHttp? = null,
		maxKernelBytes: Long = DEFAULT_MAX_KERNEL_BYTES,
		maxStackBytes: Long? = DEFAULT_MAX_STACK_BYTES,
		compiler: ModuleCompiler? = platformCompiler(),
	) : this(
		{ wasm }, userFunctions, config, log, maxMemoryPages, maxTableElements, maxGuestHeapBytes, http, maxKernelBytes,
		maxStackBytes, compiler,
	)

	private val kernel = ExtismKernel(maxKernelBytes)
	private val vars = mutableMapOf<String, ByteArray>()
	private var varBytes = 0L
	private var httpStatus = 0

	// Log output in the call running now, and whether the rest of it is being dropped.
	private var loggedBytes = 0
	private var loggingDropped = false

	/**
	 * Whether the host ran out of memory in a call, after which this instance refuses calls: chasm may be
	 * left mid-call. The module must be loaded again.
	 */
	var outOfMemory = false
		private set

	/**
	 * Whether the last call stopped partway, by trapping, running out of fuel, or being interrupted. Wasm
	 * does not unwind, so the module's own state is left as the trap found it, such as a Rust `RefCell`
	 * still borrowed, and later calls may fail on it. The module should be loaded again.
	 */
	var stoppedPartway = false
		private set

	/**
	 * Whether the module's compiled code failed in a call, which stops it partway: it failed to load, or ran
	 * out of the shallower stack compiled code has. The module should be loaded again interpreted.
	 */
	internal var compiledCodeFailed = false
		private set

	// A module using Wasm GC keeps its objects in chasm's heap, not its capped linear memory: half the host's
	// heap at most. Compiled code is held to this only between calls; within one, guardingHostHeap stops it
	// before it fills the host's heap.
	private val runtimeConfig = RuntimeConfig(
		interrupts = true,
		limits = Limits(
			cpu = CpuLimits.Metered(INSTANTIATION_FUEL.fuel),
			memory = MemoryLimits(
				linearMemory = maxMemoryPages.pages,
				tables = Bytes(maxTableElements.toLong() * TABLE_ELEMENT_BYTES),
				gcHeap = Bytes(hostHeapShare(maxGuestHeapBytes, HOST_HEAP_SHARE)),
				stack = maxStackBytes?.let { Bytes(it) },
			),
		),
	)

	private lateinit var store: Store

	/** Whether the module's code was compiled rather than interpreted. */
	internal var compiled = false
		private set
	private var compiledHeap: CompiledHeap? = null

	// Set by the heap guard, from its own thread, as it stops a call.
	@Volatile
	private var heapStopped = false

	// The call the heap guard may stop, changed only under guardLock, which a stop holds so it cannot reach a later call.
	private val guardLock = reentrantLock()
	private var guardedCall: Any? = null

	// Whether the start function or initializer ran out of compiled code's stack, which the interpreter's may hold.
	private var startedOutOfStack = false
	private val instance: Instance = failingOutOfMemory("Plugin ran out of memory starting up") {
		start(loadWasm, userFunctions, compiler)
	}
	private var calling = false

	private fun start(loadWasm: () -> ByteArray, userFunctions: List<UserFunction>, compiler: ModuleCompiler?): Instance {
		val wasm = loadWasm()
		if (compiler != null) startCompiled(compiler, wasm, userFunctions)?.let { return it }
		val module = runBlocking { module(wasm) }.orThrow("Invalid plugin module")
		store = interpreterStore(runtimeConfig)
		return initialized(module, userFunctions)
	}

	/** The module started with compiled code, or null when it could not be compiled or loaded, to be interpreted. */
	@Suppress("TooGenericExceptionCaught")
	private fun startCompiled(compiler: ModuleCompiler, wasm: ByteArray, userFunctions: List<UserFunction>): Instance? {
		val refusal = when (val load = compiler.compile(wasm, runtimeConfig)) {
			is CompiledLoad.Refused -> if (load.unexpected) load.reason else return null
			is CompiledLoad.Loaded -> try {
				store = load.store
				compiled = true
				compiledHeap = compiledHeap(load.store)
				return initialized(load.module, userFunctions)
			} catch (e: Throwable) {
				if (!e.isCodeLoadFailure() && !e.isOutOfMemory() && !startedOutOfStack) throw e
				compiled = false
				compiledHeap = null
				e.toString()
			}
		}
		log(LogLevel.Warn, "Running interpreted, as its code could not be compiled: $refusal")
		// A refused start may have run some of the module.
		releaseGuestState()
		return null
	}

	// The start function, data initialization, and the initializer share this fuel, as Extism hosts do for reactor modules.
	private fun initialized(module: Module, userFunctions: List<UserFunction>): Instance {
		val provided = (envFunctions() + userFunctions.map { it.toHost(kernel) } + RandomGet + ClockTimeGet)
			.associateBy { it.module to it.name }
		val imports = module.imports.map { import ->
			val host = provided[import.moduleName to import.entityName]
				?: throw PluginException("Plugin imports ${import.moduleName} ${import.entityName}, which the host does not provide")
			Import(import.moduleName, import.entityName, function(store, host.type, host))
		}
		setFuel(INSTANTIATION_FUEL)
		heapStopped = false
		val instance = guarded { runBlocking { instance(store, module, imports) } }.orThrowStarting("Plugin failed to start")
		INITIALIZERS.firstOrNull { name -> module.exports.any { it.name == name } }?.let { initializer ->
			guarded { invoke(instance, initializer) }.orThrowStarting("Plugin failed to initialize")
		}
		return instance
	}

	/**
	 * Runs the exported [function] on [input] and returns its output. [fuel] bounds the work done: one
	 * unit per function call or loop iteration.
	 */
	fun call(function: String, input: ByteArray, fuel: Long): ByteArray {
		require(fuel >= 0) { "Fuel must not be negative" }
		if (outOfMemory) throw PluginException("Plugin ran out of memory earlier and must be loaded again")
		// A host function re-entering the module would reset the memory and fuel of the call in progress.
		if (calling) throw PluginException("Plugin was called again while running $function")
		calling = true
		try {
			return failingOutOfMemory("Plugin ran out of memory in $function") {
				failingCodeLoad(function) { callOnce(function, input, fuel) }
			}
		} finally {
			calling = false
			// The output is copied out by now, so a kernel the call grew need not be held until the next.
			kernel.reset()
		}
	}

	/**
	 * Runs [block], turning compiled code that fails to load, which ART may find only when a call first
	 * reaches it, into a [PluginException].
	 */
	@Suppress("TooGenericExceptionCaught")
	private inline fun <T> failingCodeLoad(function: String, block: () -> T): T = try {
		block()
	} catch (e: Throwable) {
		if (!e.isCodeLoadFailure()) throw e
		compiledCodeFailed = true
		throw PluginException("Plugin's compiled code failed to load in $function: $e")
	}

	/**
	 * Runs [block], turning the host running out of memory into a [PluginException] with [message]. The
	 * plugin is the likely cause, and dropping this instance frees what it holds, so the app carries on.
	 */
	@Suppress("TooGenericExceptionCaught")
	private inline fun <T> failingOutOfMemory(message: String, block: () -> T): T = try {
		block()
	} catch (e: Throwable) {
		if (!e.isOutOfMemory()) throw e
		outOfMemory = true
		// Released before building the exception, which itself needs memory.
		releaseGuestState()
		throw PluginException(message)
	}

	/** Lets go of what the module made the host hold outside its store. */
	private fun releaseGuestState() {
		kernel.reset()
		vars.clear()
		varBytes = 0
	}

	private fun callOnce(function: String, input: ByteArray, fuel: Long): ByteArray {
		kernel.reset()
		kernel.setInput(input)
		httpStatus = 0
		loggedBytes = 0
		loggingDropped = false
		setFuel(fuel)

		stoppedPartway = true
		heapStopped = false
		val result = guarded { invoke(instance, function) }
		stoppedPartway = result is ChasmResult.Error
		if (result is ChasmResult.Error) {
			// Compiled code reports the host running out of memory mid-call as this trap, not an error it throws.
			if (compiled && (heapStopped || trapReason(result.error) == TrapReason.GUEST_HEAP_EXHAUSTED)) {
				outOfMemory = true
				releaseGuestState()
				throw PluginException("Plugin ran out of memory in $function")
			}
			if (compiled && trapReason(result.error) == TrapReason.CALL_STACK_EXHAUSTED) compiledCodeFailed = true
			if (outOfFuel(result.error)) throw PluginException("Plugin ran out of fuel in $function")
			stopReason(result.error)?.let { throw PluginException("Plugin $it in $function") }
			// A module may set an error and then trap, as AssemblyScript's abort does.
			val reason = reportedError()?.let { "$it (${result.error})" } ?: result.error
			throw PluginException("Plugin failed in $function: $reason")
		}
		val code = ((result as ChasmResult.Success).result.singleOrNull() as? NumberValue.I32)?.value
		if (code != 0) throw PluginException("Plugin reported failure from $function: ${reportedError() ?: "code $code"}")
		return kernel.read(kernel.output, kernel.outputLength)
	}

	private fun reportedError(): String? = kernel.error.takeIf { it != 0L }?.let { kernel.read(it).decodeToString() }

	/** Whether the module's Wasm GC objects hold more than [bytes] of the host's memory. */
	fun holdsGuestHeapAbove(bytes: Long): Boolean =
		if (compiled) compiledHeap?.holdsMoreThan(bytes) == true else interpretedHeapBytes(store) > bytes

	private inline fun <T> guarded(crossinline block: () -> T): T {
		if (!compiled) return block()
		val call = Any()
		guardLock.withLock { guardedCall = call }
		try {
			return guardingHostHeap({ compiledHeap?.overdrawn ?: true }, { stopForHeap(call) }) { block() }
		} finally {
			guardLock.withLock { guardedCall = null }
		}
	}

	private fun stopForHeap(call: Any) = guardLock.withLock {
		if (guardedCall === call) {
			heapStopped = true
			interrupt()
		}
	}

	fun remainingFuel(): Long = remainingFuel(store)

	/**
	 * Stops the call running now, from any thread: it fails at its next function entry or loop iteration,
	 * or, inside a host function, once that returns. False when no call was running to stop.
	 */
	fun interrupt(): Boolean = interruptStore(store)

	private fun trapReason(error: Any): TrapReason? = (error as? ExecutionError.Trapped)?.trap?.reason

	private fun outOfFuel(error: Any): Boolean = trapReason(error) == TrapReason.FUEL_EXHAUSTED || remainingFuel() == 0L

	/** Why chasm stopped the module, when a limit or [interrupt] did, or null when the module failed. */
	private fun stopReason(error: Any): String? = when (trapReason(error)) {
		TrapReason.INTERRUPTED -> "was interrupted"
		TrapReason.GUEST_HEAP_EXHAUSTED -> "ran out of memory"
		TrapReason.CALL_STACK_EXHAUSTED -> "ran out of stack"
		else -> null
	}

	/** Why chasm refused to instantiate the module, when a memory or table starts larger than its cap. */
	private fun limitReason(error: Any): String? = when (trapReason(error)) {
		TrapReason.MEMORY_LIMIT_EXCEEDED -> "needs more memory than its limit of ${memoryLimitText()}"
		TrapReason.TABLE_LIMIT_EXCEEDED -> "needs a table larger than its limit of $maxTableElements elements"
		else -> null
	}

	private fun memoryLimitText(): String =
		if (maxMemoryPages % PAGES_PER_MIB == 0) "${maxMemoryPages / PAGES_PER_MIB} MiB" else "$maxMemoryPages pages"

	private fun <S> ChasmResult<S, ExecutionError>.orThrowStarting(context: String): S {
		if (this is ChasmResult.Error) {
			if (compiled && heapStopped) {
				outOfMemory = true
				throw PluginException("Plugin ran out of memory starting up")
			}
			if (compiled && trapReason(error) == TrapReason.CALL_STACK_EXHAUSTED) startedOutOfStack = true
			limitReason(error)?.let { throw PluginException("Plugin $it") }
			if (outOfFuel(error)) throw PluginException("Plugin ran out of fuel starting up")
			stopReason(error)?.let { throw PluginException("Plugin $it starting up") }
		}
		return orThrow(context)
	}

	private fun setFuel(fuel: Long) {
		resetFuel(store)
		addFuel(store, fuel)
	}

	private fun envFunctions(): List<Host> {
		fun env(name: String, params: String, results: String, body: (Args) -> Long) =
			Host(ENV, name, params, results, body)

		fun text(offset: Long) = kernel.read(offset).decodeToString()
		fun logAt(level: LogLevel): (Args) -> Long = { logLine(level, it[0]); 0 }

		return listOf(
			env("alloc", "I", "I") { kernel.alloc(it[0]) },
			env("free", "I", "") { kernel.free(it[0]); 0 },
			env("length", "I", "I") { kernel.length(it[0]) },
			env("length_unsafe", "I", "I") { kernel.length(it[0]) },
			env("load_u8", "I", "i") { kernel.loadU8(it[0]).toLong() },
			env("load_u64", "I", "I") { kernel.loadU64(it[0]) },
			env("store_u8", "Ii", "") { kernel.storeU8(it[0], it[1].toInt()); 0 },
			env("store_u64", "II", "") { kernel.storeU64(it[0], it[1]); 0 },
			env("input_offset", "", "I") { kernel.input },
			env("input_length", "", "I") { kernel.inputLength() },
			env("input_load_u8", "I", "i") { kernel.inputLoadU8(it[0]).toLong() },
			env("input_load_u64", "I", "I") { kernel.inputLoadU64(it[0]) },
			env("output_set", "II", "") { kernel.outputSet(it[0], it[1]); 0 },
			env("error_set", "I", "") { kernel.errorSet(it[0]); 0 },
			env("config_get", "I", "I") { config[text(it[0])]?.let { value -> kernel.write(value.encodeToByteArray()) } ?: 0 },
			env("var_get", "I", "I") { vars[text(it[0])]?.let(kernel::write) ?: 0 },
			env("var_set", "II", "") { setVar(it[0], it[1]); 0 },
			env("log_trace", "I", "", logAt(LogLevel.Trace)),
			env("log_debug", "I", "", logAt(LogLevel.Debug)),
			env("log_info", "I", "", logAt(LogLevel.Info)),
			env("log_warn", "I", "", logAt(LogLevel.Warn)),
			env("log_error", "I", "", logAt(LogLevel.Error)),
			env("get_log_level", "", "i") { LogLevel.Info.ordinal.toLong() },
			env("http_request", "II", "I") { httpRequest(it[0], it[1]) },
			env("http_status_code", "", "i") { httpStatus.toLong() },
			// Extism's newer import; response headers are not kept, so there are none to give.
			env("http_headers", "", "I") { 0 },
		)
	}

	/** A variable costs its key's characters plus its value's bytes. */
	private fun setVar(keyOffset: Long, valueOffset: Long) {
		val keyLength = kernel.length(keyOffset)
		val valueLength = if (valueOffset == 0L) 0 else kernel.length(valueOffset)
		// Checked before copying either out of the kernel.
		require(keyLength + valueLength <= MAX_VAR_BYTES) { "Variables are limited to $MAX_VAR_BYTES bytes" }
		val key = kernel.read(keyOffset, keyLength).decodeToString()
		val old = vars[key]
		val freed = old?.let { key.length + it.size } ?: 0
		if (valueOffset == 0L) {
			vars.remove(key)
			varBytes -= freed
			return
		}
		require(old != null || vars.size < MAX_VARS) { "Variables are limited to $MAX_VARS" }
		val cost = key.length + valueLength
		require(varBytes - freed + cost <= MAX_VAR_BYTES) { "Variables are limited to $MAX_VAR_BYTES bytes" }
		vars[key] = kernel.read(valueOffset, valueLength)
		varBytes += cost - freed
	}

	/** Cuts a long line short, and drops a call's log output past its cap. */
	private fun logLine(level: LogLevel, offset: Long) {
		if (loggingDropped) return
		val length = kernel.length(offset)
		val shown = minOf(length, MAX_LOG_LINE_BYTES.toLong()).toInt()
		if (loggedBytes + shown > MAX_LOG_BYTES_PER_CALL) {
			loggingDropped = true
			log(LogLevel.Warn, "Logged over $MAX_LOG_BYTES_PER_CALL bytes in one call; the rest of its log is dropped")
			return
		}
		loggedBytes += shown
		val text = kernel.read(offset, shown.toLong()).decodeToString()
		log(level, if (shown < length) "$text… (${length - shown} more bytes)" else text)
	}

	/** Blocks until the response arrives; [PluginHttp]'s timeouts bound it, since an interrupt waits for it. */
	private fun httpRequest(request: Long, body: Long): Long {
		val client = http ?: throw HostFunctionException("HTTP is not available to this plugin")
		val parsed = HttpJson.decodeFromString(ExtismHttpRequest.serializer(), kernel.read(request).decodeToString())
		val bytes = if (body == 0L) null else kernel.read(body)
		@Suppress("TooGenericExceptionCaught")
		val response = try {
			client.send(PluginHttpRequest(parsed.url, parsed.method ?: "GET", parsed.headers, bytes))
		} catch (e: Exception) {
			throw HostFunctionException("http_request to ${parsed.url}: ${e.message}")
		}
		httpStatus = response.status
		return if (response.body.isEmpty()) 0 else kernel.write(response.body)
	}

	@Serializable
	private class ExtismHttpRequest(
		val url: String,
		val method: String? = null,
		val headers: Map<String, String> = emptyMap(),
	)

	/**
	 * A host function in Extism's `extism:host/user` namespace. Arguments and the result are kernel
	 * offsets: read them with [UserCall.read], return [UserCall.write]'s offset, or 0 for none.
	 */
	class UserFunction(
		val name: String,
		val params: Int,
		val returnsValue: Boolean,
		val body: UserCall.(args: Args) -> Long,
	) {
		internal fun toHost(kernel: ExtismKernel) =
			Host(USER, name, "I".repeat(params), if (returnsValue) "I" else "") { UserCall(kernel).body(it) }
	}

	class UserCall internal constructor(private val kernel: ExtismKernel) {
		fun read(offset: Long): ByteArray = kernel.read(offset)
		fun write(bytes: ByteArray): Long = kernel.write(bytes)
	}

	/** A host call's arguments, read in place from the interpreter's stack. Valid only during the call. */
	class Args internal constructor() {
		internal var stack: LongArray = EMPTY
		internal var base = 0

		operator fun get(index: Int): Long = stack[base + index]

		private companion object {
			val EMPTY = LongArray(0)
		}
	}

	enum class LogLevel { Trace, Debug, Info, Warn, Error }

	internal abstract class Provided(val module: String, val name: String, params: String, results: String) : HostFunction {
		/** `I` is i64 and `i` is i32. */
		val type: FunctionType = FunctionTypeBuilder().apply {
			params { params.forEach { it.valueType(this) } }
			results { results.forEach { it.valueType(this) } }
		}.build()

		private fun Char.valueType(list: ValueTypeListBuilder) {
			if (this == 'I') list.i64() else list.i32()
		}

		/** Turns a failure, such as a pointer outside the plugin's memory, into a trap with [name]. */
		protected inline fun <T> trapping(block: () -> T): T = try {
			block()
		} catch (e: HostFunctionException) {
			throw e
		} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
			throw HostFunctionException("$name: ${e.message}")
		}
	}

	/** A failure in [body] traps the plugin with its message. */
	internal class Host(
		module: String,
		name: String,
		params: String,
		results: String,
		private val body: (Args) -> Long,
	) : Provided(module, name, params, results) {
		private val returnsValue = results.isNotEmpty()
		private val args = Args()

		context(stack: HostStack, references: HostReferenceStack, module: HostModuleInstance, resources: HostResources)
		override fun invoke(parameters: HostParameters, results: HostResults) {
			args.stack = stack
			args.base = parameters
			val value = try {
				body(args)
			} catch (e: HostFunctionException) {
				throw e
			} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
				throw HostFunctionException("$name: ${e.message}")
			}
			if (returnsValue) stack[results] = value
		}
	}

	/** WASI's randomness, which Kotlin/Wasm's standard library needs. */
	private object RandomGet : Provided("wasi_snapshot_preview1", "random_get", "ii", "i") {
		context(stack: HostStack, references: HostReferenceStack, module: HostModuleInstance, resources: HostResources)
		override fun invoke(parameters: HostParameters, results: HostResults) {
			val pointer = parameters.readI32(0)
			val length = parameters.readI32(1)
			trapping { require(length >= 0) { "Length $length refused" } }
			// In chunks, so asking for more than the module's memory holds cannot make the host allocate it.
			val chunk = ByteArray(minOf(length, CHUNK_BYTES))
			trapping {
				withMemory(0) {
					var done = 0
					while (done < length) {
						val count = minOf(chunk.size, length - done)
						Random.nextBytes(chunk, 0, count)
						for (i in 0 until count) writeI8(pointer + done + i, chunk[i])
						done += count
					}
				}
			}
			results.writeI32(0, 0)
		}

		private const val CHUNK_BYTES = 64 * 1024
	}

	/** WASI's clocks, which kotlinx.serialization on Kotlin/Wasm needs: wall time, and a monotonic time for anything else. */
	private object ClockTimeGet : Provided("wasi_snapshot_preview1", "clock_time_get", "iIi", "i") {
		private val start = TimeSource.Monotonic.markNow()

		context(stack: HostStack, references: HostReferenceStack, module: HostModuleInstance, resources: HostResources)
		override fun invoke(parameters: HostParameters, results: HostResults) {
			val nanos = if (parameters.readI32(0) == REALTIME) {
				Clock.System.now().let { it.epochSeconds * NANOS_PER_SECOND + it.nanosecondsOfSecond }
			} else {
				start.elapsedNow().inWholeNanoseconds
			}
			val pointer = parameters.readI32(2)
			trapping { withMemory(0) { writeI64(pointer, nanos) } }
			results.writeI32(0, 0)
		}

		private const val REALTIME = 0
		private const val NANOS_PER_SECOND = 1_000_000_000L
	}

	private companion object {
		const val ENV = "extism:host/env"
		const val USER = "extism:host/user"
		val INITIALIZERS = listOf("_initialize", "__wasm_call_ctors")
		val HttpJson = Json { ignoreUnknownKeys = true }

		const val HOST_HEAP_SHARE = 2

		/** chasm counts a table element as eight bytes against its table cap. */
		const val TABLE_ELEMENT_BYTES = 8

		const val INSTANTIATION_FUEL = 10_000_000L

		/** Extism's own default for what a plugin's variables may take. */
		const val MAX_VAR_BYTES = 1024 * 1024

		/** Bounds the map's overhead per variable, which [MAX_VAR_BYTES] does not count. */
		const val MAX_VARS = 1024

		const val MAX_LOG_LINE_BYTES = 4 * 1024

		/** Android's file logger queues lines without bound, so a plugin logging in a loop could fill the heap. */
		const val MAX_LOG_BYTES_PER_CALL = 64 * 1024
	}
}

class PluginException(message: String) : Exception(message)

/** Linear memory comes in 64 KiB pages. */
internal const val PAGES_PER_MIB = 16

const val DEFAULT_MAX_MEMORY_PAGES = PluginManifest.DEFAULT_MEMORY_MIB * PAGES_PER_MIB

const val DEFAULT_MAX_TABLE_ELEMENTS = 100_000

/**
 * How much a plugin's Wasm GC objects may hold at once. A call holds everything it allocates until it
 * returns; Kotlin/Wasm's style report on a 300,000-word novel needs 768 MiB.
 */
const val DEFAULT_MAX_GUEST_HEAP_BYTES = 1024L * 1024 * 1024

/**
 * How much a plugin's kernel may hold at once: the host side of Extism's memory, where a call's input,
 * output, and host function results live. Lower on a small host heap; see [ExtismKernel].
 */
const val DEFAULT_MAX_KERNEL_BYTES = 256L * 1024 * 1024

/** How much a call's stack may take: null is chasm's own default, 16 MiB on Android and its 256 MiB ceiling elsewhere. */
val DEFAULT_MAX_STACK_BYTES: Long? = null

private fun <S> ChasmResult<S, *>.orThrow(context: String): S = when (this) {
	is ChasmResult.Success -> result
	is ChasmResult.Error -> throw PluginException("$context: $error")
}
