package com.darkrockstudios.apps.hammer.common

import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.migrator.DataMigrator
import com.darkrockstudios.apps.hammer.common.dependencyinjection.aboutLibrariesModule
import com.darkrockstudios.apps.hammer.common.dependencyinjection.imageLoadingModule
import com.darkrockstudios.apps.hammer.common.compose.plugin.pluginUiModule
import com.darkrockstudios.apps.hammer.operations.plugin.PluginRegistry
import kotlinx.coroutines.runBlocking
import org.koin.mp.KoinPlatform.getKoin
import platform.Foundation.NSProcessInfo

private const val UI_TESTING_ARGUMENT = "--uitesting"

fun initializeHammerApp() {
	logStartupBanner()

	val pluginRegistry = PluginRegistry()

	initializeKoin(
		extraModules = listOf(
			imageLoadingModule,
			aboutLibrariesModule,
			pluginUiModule(),
			pluginRegistry.koinModule(),
		)
	)

	// Run data migrations before the UI starts, matching Android (HammerApplication) and
	// desktop (Main). Without this iOS would never run global or per-project migrations.
	runBlocking { getKoin().get<DataMigrator>().handleDataMigration() }

	// A coach mark's scrim swallows the first tap on the control it dims, which breaks UI tests.
	if (NSProcessInfo.processInfo.arguments.contains(UI_TESTING_ARGUMENT)) {
		runBlocking { getKoin().get<GlobalSettingsStore>().updateSettings { it.copy(tipsEnabled = false) } }
	}
}
