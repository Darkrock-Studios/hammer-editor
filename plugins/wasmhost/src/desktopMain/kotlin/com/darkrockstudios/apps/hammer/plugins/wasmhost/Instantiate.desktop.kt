package com.darkrockstudios.apps.hammer.plugins.wasmhost

import io.github.charlietap.chasm.compiled.ClassInput
import io.github.charlietap.chasm.compiled.module
import io.github.charlietap.chasm.config.RuntimeConfig
import io.github.charlietap.chasm.embedding.error.ModuleError
import io.github.charlietap.chasm.embedding.shapes.ChasmResult
import io.github.charlietap.chasm.embedding.shapes.Module
import io.github.charlietap.chasm.jvm.ClassOutput
import io.github.charlietap.chasm.jvm.CompileConfig
import io.github.charlietap.chasm.jvm.CompileTarget
import io.github.charlietap.chasm.jvm.compile
import okio.Path
import java.nio.file.Path as NioPath

internal actual fun platformCompiler(cacheDirectory: Path?): ModuleCompiler? =
	if (System.getProperty("hammer.wasm.interpret") == "true") null else CachingCompiler(HotSpotBackend, cacheDirectory?.toNioPath())

private object HotSpotBackend : CompilerBackend {
	override suspend fun compileToJar(wasm: ByteArray, jar: NioPath, className: String, config: RuntimeConfig): String? =
		when (val result = compile(wasm, ClassOutput.jar(jar), config(className, config))) {
			is ChasmResult.Success -> null
			is ChasmResult.Error -> result.error.toString()
		}

	override fun loadJar(jar: NioPath, className: String): ChasmResult<Module, ModuleError> = module(ClassInput.jar(jar), className)

	override suspend fun compileInMemory(wasm: ByteArray, className: String, config: RuntimeConfig): ChasmResult<Module, String> {
		val output = ClassOutput.memory()
		val compiled = compile(wasm, output, config(className, config))
		if (compiled is ChasmResult.Error) return ChasmResult.Error(compiled.error.toString())
		return when (val loaded = module(ClassInput.memory(output.classFiles, output.resources), className)) {
			is ChasmResult.Success -> loaded
			is ChasmResult.Error -> ChasmResult.Error(loaded.error.toString())
		}
	}

	private fun config(className: String, runtime: RuntimeConfig) = CompileConfig(className, CompileTarget.HOTSPOT, runtime)
}
