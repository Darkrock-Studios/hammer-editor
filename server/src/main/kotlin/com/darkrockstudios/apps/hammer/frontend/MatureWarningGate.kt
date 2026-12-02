package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.frontend.data.AcceptedMatureStory
import com.darkrockstudios.apps.hammer.frontend.data.MatureAcceptedSession
import com.darkrockstudios.apps.hammer.frontend.data.UserSession
import com.darkrockstudios.apps.hammer.project.ProjectAccessResolver
import com.darkrockstudios.apps.hammer.project.ProjectAccessResult
import com.darkrockstudios.apps.hammer.story.StoryMatureWarningRepository
import io.ktor.server.application.ApplicationCall
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** How long one browser's "I'm 18 or over" lasts for a story before it asks again. */
val MATURE_ACCEPTED_LIFETIME = 30.days

/**
 * The most accepted stories one browser keeps; the oldest goes first. Keeps the encrypted cookie
 * well inside the browsers' 4 KB limit.
 */
const val MAX_MATURE_ACCEPTED = 12

/**
 * The mature content warning. A story the author marked as mature is answered with the warning page
 * instead of the story, and its images, read beacon and kudos are refused, until the reader accepts
 * it. The owner and the story's co-authors never see it. The warning asks; it doesn't verify.
 */
class MatureWarningGate(
	private val storyMatureWarningRepository: StoryMatureWarningRepository,
	private val projectAccessResolver: ProjectAccessResolver,
	private val clock: Clock,
) {
	suspend fun isOn(ownerId: Long, projectUuid: ProjectId): Boolean =
		storyMatureWarningRepository.isOn(ownerId, projectUuid)

	/** Whether this request must get the warning instead of the story owned by [ownerId]. */
	suspend fun mustWarn(call: ApplicationCall, ownerId: Long, projectUuid: ProjectId): Boolean {
		if (!isOn(ownerId, projectUuid)) return false
		if (call.hasAcceptedMature(projectUuid, clock.now())) return false
		val viewerId = call.sessions.get<UserSession>()?.userId ?: return true
		if (viewerId == ownerId) return false
		return projectAccessResolver.resolve(viewerId, projectUuid) !is ProjectAccessResult.Granted
	}

	/** Remembers in this browser, for [MATURE_ACCEPTED_LIFETIME], that the reader accepted this story's warning. */
	fun accept(call: ApplicationCall, projectUuid: ProjectId) {
		call.rememberMatureAccepted(projectUuid, clock.now())
	}
}

private fun ApplicationCall.hasAcceptedMature(projectUuid: ProjectId, now: Instant): Boolean {
	val key = projectUuid.id.lowercase()
	val nowMillis = now.toEpochMilliseconds()
	return sessions.get<MatureAcceptedSession>()?.stories.orEmpty()
		.any { it.projectUuid == key && it.expires > nowMillis }
}

private fun ApplicationCall.rememberMatureAccepted(projectUuid: ProjectId, now: Instant) {
	val key = projectUuid.id.lowercase()
	val nowMillis = now.toEpochMilliseconds()
	val kept = sessions.get<MatureAcceptedSession>()?.stories.orEmpty()
		.filter { it.projectUuid != key && it.expires > nowMillis }
	val entry = AcceptedMatureStory(projectUuid = key, expires = (now + MATURE_ACCEPTED_LIFETIME).toEpochMilliseconds())
	sessions.set(MatureAcceptedSession(stories = (kept + entry).takeLast(MAX_MATURE_ACCEPTED)))
}
