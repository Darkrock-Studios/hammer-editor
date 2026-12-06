package com.darkrockstudios.apps.hammer.frontend.data

import kotlinx.serialization.Serializable

/** The mature stories whose age warning this browser's reader accepted. */
@Serializable
data class MatureAcceptedSession(
	val stories: List<AcceptedMatureStory> = emptyList(),
)

@Serializable
data class AcceptedMatureStory(
	/** The story's project uuid, lowercase. */
	val projectUuid: String,
	/** Epoch milliseconds. */
	val expires: Long,
)
