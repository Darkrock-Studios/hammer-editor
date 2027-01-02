package com.darkrockstudios.apps.hammer.desktop.graal

import dev.nucleusframework.graalvm.GraalVmInitializer

/**
 * `nucleusApplication` sets up the native image's library paths, but the command line never reaches it,
 * and exports load Skiko. So it is done here, before either.
 */
fun main(args: Array<String>) {
	GraalVmInitializer.initialize()
	com.darkrockstudios.apps.hammer.desktop.main(args)
}
