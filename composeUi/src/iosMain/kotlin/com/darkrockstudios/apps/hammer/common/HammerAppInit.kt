package com.darkrockstudios.apps.hammer.common

import com.darkrockstudios.apps.hammer.common.data.migrator.DataMigrator
import com.darkrockstudios.apps.hammer.common.data.secrets.KeychainSecretDatasource
import com.darkrockstudios.apps.hammer.common.dependencyinjection.aboutLibrariesModule
import com.darkrockstudios.apps.hammer.common.dependencyinjection.imageLoadingModule
import com.darkrockstudios.apps.hammer.common.compose.plugin.pluginUiModule
import com.darkrockstudios.apps.hammer.operations.plugin.PluginRegistry
import com.darkrockstudios.apps.hammer.plugins.wasmhost.RuntimePlugins
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import org.koin.mp.KoinPlatform.getKoin

fun initializeHammerApp() {
	logStartupBanner()

	val runtimePlugins = RuntimePlugins.inConfigDirectory(FileSystem.SYSTEM, KeychainSecretDatasource())
	val pluginRegistry = PluginRegistry().also(runtimePlugins::activate)

	initializeKoin(
		extraModules = listOf(
			imageLoadingModule,
			aboutLibrariesModule,
			pluginUiModule(),
			runtimePlugins.koinModule(),
			pluginRegistry.koinModule(),
		)
	)

	// Run data migrations before the UI starts, matching Android (HammerApplication) and
	// desktop (Main). Without this iOS would never run global or per-project migrations.
	runBlocking { getKoin().get<DataMigrator>().handleDataMigration() }
}
