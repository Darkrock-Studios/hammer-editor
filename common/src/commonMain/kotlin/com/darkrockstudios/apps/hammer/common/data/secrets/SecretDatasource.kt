package com.darkrockstudios.apps.hammer.common.data.secrets

import org.koin.core.module.Module

/**
 * Strings kept encrypted at rest in app-private storage, by key, such as plugins' secret settings. Each
 * platform's store belongs to this machine and user, so its values never travel with a workspace.
 */
interface SecretDatasource {
	fun get(key: String): String?

	/** An empty [value] removes [key]. Throws [okio.IOException] when it cannot be saved. */
	fun put(key: String, value: String)

	/** Removes every key starting with [prefix]. Throws [okio.IOException] when they cannot be. */
	fun removeAll(prefix: String)
}

/** Provides the platform's [SecretDatasource]. */
expect val secretDatasourceModule: Module
