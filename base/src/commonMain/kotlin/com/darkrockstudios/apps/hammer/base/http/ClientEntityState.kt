package com.darkrockstudios.apps.hammer.base.http

import kotlinx.serialization.Serializable

@Serializable
data class ClientEntityState(
	val entities: Set<EntityHash>
)

@Serializable
data class EntityHash(
	val id: Int,
	val hash: String,
	/** Hash of a note's property bag. Null for other types, and from a sender that doesn't know about bags. */
	val bagHash: String? = null,
)