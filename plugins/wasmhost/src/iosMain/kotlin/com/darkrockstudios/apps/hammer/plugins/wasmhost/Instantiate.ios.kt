package com.darkrockstudios.apps.hammer.plugins.wasmhost

import okio.Path

internal actual fun platformCompiler(cacheDirectory: Path?): ModuleCompiler? = null

internal actual fun Throwable.isCodeLoadFailure(): Boolean = false
