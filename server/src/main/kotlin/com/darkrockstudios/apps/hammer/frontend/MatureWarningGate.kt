package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.database.StoryMatureWarningDao
import com.darkrockstudios.apps.hammer.frontend.data.UserSession
import com.darkrockstudios.apps.hammer.project.ProjectAccessResolver
import com.darkrockstudios.apps.hammer.project.ProjectAccessResult
import com.darkrockstudios.apps.hammer.projects.ProjectsRepository
import io.ktor.http.Cookie
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import kotlin.time.Duration.Companion.days

/** Set on a browser whose reader said they are 18 or over, for one story: the name ends in its project row id. */
const val MATURE_ACCEPTED_COOKIE_PREFIX = "hammer_mature_"

/** How long one browser's "I'm 18 or over" lasts for a story before it asks again. */
private val MATURE_ACCEPTED_MAX_AGE = 30.days

/**
 * The mature content warning. A story the author marked as mature is answered with the warning page
 * instead of the story, and its images, read beacon and kudos are refused, until the reader accepts
 * it. The owner and the story's co-authors never see it. The warning asks; it doesn't verify.
 */
class MatureWarningGate(
	private val storyMatureWarningDao: StoryMatureWarningDao,
	private val projectsRepository: ProjectsRepository,
	private val projectAccessResolver: ProjectAccessResolver,
) {
	suspend fun isOn(projectRowId: Long): Boolean = storyMatureWarningDao.isOn(projectRowId)

	/** The story's project row id when the author turned the warning on for it, otherwise null. */
	suspend fun flaggedProjectRowId(ownerId: Long, projectUuid: ProjectId): Long? {
		val rowId = projectsRepository.findProjectRowId(ownerId, projectUuid) ?: return null
		return rowId.takeIf { isOn(it) }
	}

	/** Whether this request must get the warning instead of the story owned by [ownerId]. */
	suspend fun mustWarn(call: ApplicationCall, ownerId: Long, projectUuid: ProjectId): Boolean {
		val rowId = flaggedProjectRowId(ownerId, projectUuid) ?: return false
		if (call.request.cookies[MATURE_ACCEPTED_COOKIE_PREFIX + rowId] == ACCEPTED) return false
		val viewerId = call.sessions.get<UserSession>()?.userId ?: return true
		if (viewerId == ownerId) return false
		return projectAccessResolver.resolve(viewerId, projectUuid) !is ProjectAccessResult.Granted
	}
}

private const val ACCEPTED = "1"

/** Remembers in this browser, for 30 days, that the reader said they are 18 or over for this story. */
fun ApplicationCall.rememberMatureAccepted(projectRowId: Long) {
	response.cookies.append(
		Cookie(
			name = MATURE_ACCEPTED_COOKIE_PREFIX + projectRowId,
			value = ACCEPTED,
			maxAge = MATURE_ACCEPTED_MAX_AGE.inWholeSeconds.toInt(),
			// Every public story route is under /a/.
			path = "/a/",
			// Behind a TLS-terminating proxy the scheme is right only when the server trusts the
			// proxy's X-Forwarded-Proto.
			secure = request.origin.scheme == "https",
			httpOnly = true,
			extensions = mapOf("SameSite" to "Lax"),
		)
	)
}
