package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.compiled.DexInput
import io.github.charlietap.chasm.compiled.module
import io.github.charlietap.chasm.config.RuntimeConfig
import io.github.charlietap.chasm.dex.CompileConfig
import io.github.charlietap.chasm.dex.CompileError
import io.github.charlietap.chasm.dex.DexOutput
import io.github.charlietap.chasm.dex.compile
import io.github.charlietap.chasm.embedding.error.ModuleError
import io.github.charlietap.chasm.embedding.shapes.ChasmResult
import io.github.charlietap.chasm.embedding.shapes.Module
import okio.Path
import java.nio.file.Path as NioPath

internal actual fun platformCompiler(cacheDirectory: Path?): ModuleCompiler? =
	CachingCompiler(DexBackend, cacheDirectory?.toNioPath())

// ART verifies, optimizes and caches DEX it loads from a file, but not from memory.
private object DexBackend : CompilerBackend {
	override suspend fun compileToJar(wasm: ByteArray, jar: NioPath, className: String, config: RuntimeConfig): Refusal? =
		when (val result = compile(wasm, DexOutput.jar(jar), CompileConfig(className, config))) {
			is ChasmResult.Success -> null
			is ChasmResult.Error -> result.error.toRefusal()
		}

	override fun loadJar(jar: NioPath, className: String): ChasmResult<Module, ModuleError> = module(DexInput.jar(jar), className)

	override suspend fun compileInMemory(wasm: ByteArray, className: String, config: RuntimeConfig): ChasmResult<Module, Refusal> {
		val output = DexOutput.memory()
		val compiled = compile(wasm, output, CompileConfig(className, config))
		if (compiled is ChasmResult.Error) return ChasmResult.Error(compiled.error.toRefusal())
		return when (val loaded = module(DexInput.memory(output.dexFiles, output.resources), className)) {
			is ChasmResult.Success -> loaded
			is ChasmResult.Error -> ChasmResult.Error(Refusal(loaded.error.toString()))
		}
	}
}

// chasm checks a module's memories and tables against the limits as it compiles.
private fun CompileError.toRefusal() = Refusal(toString(), limits = stage == CompileError.Stage.CONFIGURATION)
