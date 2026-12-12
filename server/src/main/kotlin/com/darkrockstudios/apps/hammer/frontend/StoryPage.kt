package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.database.ReaderDay
import com.darkrockstudios.apps.hammer.frontend.utils.ProjectName
import com.darkrockstudios.apps.hammer.frontend.utils.Toast
import com.darkrockstudios.apps.hammer.frontend.utils.applyRevalidationHeaders
import com.darkrockstudios.apps.hammer.frontend.utils.authenticatedOnly
import com.darkrockstudios.apps.hammer.frontend.utils.findProjectByUrlSegment
import com.darkrockstudios.apps.hammer.frontend.utils.findStoryProject
import com.darkrockstudios.apps.hammer.frontend.utils.formatInstant
import com.darkrockstudios.apps.hammer.frontend.utils.formatSyncDate
import com.darkrockstudios.apps.hammer.frontend.utils.getLocale
import com.darkrockstudios.apps.hammer.frontend.utils.localizedMsg
import com.darkrockstudios.apps.hammer.frontend.utils.matchesETag
import com.darkrockstudios.apps.hammer.frontend.utils.msg
import com.darkrockstudios.apps.hammer.frontend.utils.pageETag
import com.darkrockstudios.apps.hammer.frontend.utils.renderTemplate
import com.darkrockstudios.apps.hammer.frontend.utils.requireUser
import com.darkrockstudios.apps.hammer.frontend.utils.respondHtmlWithToast
import com.darkrockstudios.apps.hammer.frontend.utils.respondTemplateWithToast
import com.darkrockstudios.apps.hammer.frontend.utils.sceneTreeModel
import com.darkrockstudios.apps.hammer.kudos.StoryKudosRepository
import com.darkrockstudios.apps.hammer.monitoring.StoryReaderRepository
import com.darkrockstudios.apps.hammer.project.ProjectAccessResolver
import com.darkrockstudios.apps.hammer.project.ProjectMemberRepository
import com.darkrockstudios.apps.hammer.project.ServerProjectDataRepository
import com.darkrockstudios.apps.hammer.project.UncheckedOwner
import com.darkrockstudios.apps.hammer.project.access.ProjectAccessRepository
import com.darkrockstudios.apps.hammer.projects.ProjectsRepository
import com.darkrockstudios.apps.hammer.story.StoryImageLinks
import com.darkrockstudios.apps.hammer.story.StoryImageService
import com.darkrockstudios.apps.hammer.story.StoryMatureWarningRepository
import com.darkrockstudios.apps.hammer.story.StoryRendererService
import com.darkrockstudios.apps.hammer.story.StoryResult
import com.darkrockstudios.apps.hammer.utilities.ServerResult
import com.darkrockstudios.apps.hammer.utilities.truncateToUtcDay
import com.darkrockstudios.apps.hammer.plugins.R
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.htmx.hx
import io.ktor.server.mustache.MustacheContent
import io.ktor.server.plugins.origin
import io.ktor.server.request.host
import io.ktor.server.request.port
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.sessions
import java.text.NumberFormat
import java.time.ZoneOffset
import java.util.Locale
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@OptIn(UncheckedOwner::class)
fun Route.storyPage(
	storyRendererService: StoryRendererService,
	projectAccessRepository: ProjectAccessRepository,
	projectsRepository: ProjectsRepository,
	accountsRepository: AccountsRepository,
	reviewRepository: com.darkrockstudios.apps.hammer.review.ReviewRepository,
	storyReaderRepository: StoryReaderRepository,
	storyKudosRepository: StoryKudosRepository,
	serverProjectDataRepository: ServerProjectDataRepository,
	storyImageService: StoryImageService,
	projectMemberRepository: ProjectMemberRepository,
	projectAccessResolver: ProjectAccessResolver,
	clock: kotlin.time.Clock,
	storyMatureWarningRepository: StoryMatureWarningRepository,
) {
	authenticatedOnly {
		route("/story/{projectName}") {
			// The owner and co-authors may see every image in the project, so these links are unsigned.
			get("/image/{imageId}") {
				val session = call.sessions.requireUser()
				val imageId = call.parameters["imageId"]?.toIntOrNull()
				val project = call.parameters["projectName"]
					?.let { findStoryProject(projectsRepository, projectAccessResolver, session.userId, it) }
				if (imageId == null || project == null) {
					call.respond(HttpStatusCode.NotFound)
					return@get
				}

				call.respondStoryImage(
					storyImageService = storyImageService,
					owner = project.owner,
					projectDef = project.projectDef,
					imageId = imageId,
				)
			}

			get {
				val session = call.sessions.requireUser()
				val projectNameParam = call.parameters["projectName"]

				if (projectNameParam.isNullOrBlank()) {
					call.respond(HttpStatusCode.BadRequest)
					return@get
				}

				val project = findStoryProject(projectsRepository, projectAccessResolver, session.userId, projectNameParam)
				if (project == null) {
					call.respond(HttpStatusCode.NotFound)
					return@get
				}

				val projectId = project.projectId
				val projectNameForUrl = project.segment
				val coverImageId =
					storyCoverImageId(serverProjectDataRepository, storyImageService, project.owner, project.projectDef)

				val locale = call.getLocale()
				// Everything but the story's own numbers, which the story version below stands in for.
				val model = call.withDefaults(
					mapOf(
						"page_stylesheet" to "/assets/css/story.css",
						"page_script" to "/assets/js/story.js",
						"page_pre_scripts" to listOfNotNull(
							"/assets/js/review-form-logic.js".takeIf { project.isOwner },
							"/assets/js/story-read-logic.js",
						),
						"projectName" to project.name,
						"projectNameForUrl" to projectNameForUrl,
						"projectKey" to project.uuid,
						"readUrl" to "/story/$projectNameForUrl/read",
						"lastSync" to formatSyncDate(project.lastSync),
						"isOwner" to project.isOwner,
					)
				)
				if (coverImageId != null) {
					model["coverImageUrl"] = authorImageUrl(projectNameForUrl, coverImageId)
				}

				// A co-author's page is the story and a way to leave; every owner control is absent.
				if (project.isOwner) {
					val account = accountsRepository.getAccount(session.userId)
					val hasPenName = !account.pen_name.isNullOrBlank()

					val isPublished = projectAccessRepository.isPublished(session.userId, projectId)
					val hasAnyAccess = projectAccessRepository.hasAnyAccess(session.userId, projectId)
					val accessEntries = projectAccessRepository.getPrivateAccessEntries(session.userId, projectId)

					val numericProjectId = projectsRepository.findProjectRowId(session.userId, projectId)
					val totalReaders = numericProjectId
						?.let { storyReaderRepository.totalReadersForProject(it) } ?: 0L
					val readerBars = numericProjectId
						?.let { storyReaderRepository.dailyReadersForProject(it, clock.now() - 30.days) }
						?.let { buildReaderBars(it, clock.now()) }
						?: emptyList()
					val publicUrl = if (hasAnyAccess && hasPenName) {
						call.constructPublicUrl(account.pen_name, project.name, project.uuid)
					} else {
						""
					}

					val reviewModels = call.reviewCards(reviewRepository, session.userId, projectId)
					model.putAll(
						mapOf(
							"reviews" to reviewModels,
							"hasReviews" to reviewModels.isNotEmpty(),
							"hasPenName" to hasPenName,
							"isPublished" to isPublished,
							"hasAnyAccess" to hasAnyAccess,
							"publicUrl" to publicUrl,
							"accessEntries" to accessEntries,
							"hasAccessEntries" to accessEntries.isNotEmpty(),
							"hasReaderStats" to (numericProjectId != null),
							"totalReaders" to formatCount(locale, totalReaders),
							"readerBars" to readerBars,
							"hasReaderBars" to readerBars.any { (it["height"] as Int) > 0 },
						)
					)
					model.putAll(
						call.coAuthorPanelModel(projectMemberRepository, session.userId, projectId, projectNameForUrl, hasPenName)
					)
					if (numericProjectId != null) {
						model.putAll(call.kudosPanelModel(storyKudosRepository, numericProjectId, isPublished, model))
						model["matureWarningSetting"] = storyMatureWarningRepository.isOn(numericProjectId)
					}
				} else {
					model["sharedBy"] = localizedMsg(
						locale,
						"story_shared_by",
						project.ownerName ?: localizedMsg(locale, "dashboard_shared_by_unknown"),
					)
				}

				// An unchanged story is answered without reading or counting its scenes.
				val etag = storyRendererService.prepareExport(project.owner, projectId)
					?.let { pageETag(model, it.version) }
				if (etag != null && call.matchesETag(etag)) {
					call.applyRevalidationHeaders(etag)
					call.respond(HttpStatusCode.NotModified)
					return@get
				}

				val (status, content) = when (
					val result = storyRendererService.storyOverview(project.owner, projectId)
				) {
					is StoryResult.Success -> {
						val overview = result.value
						model.putAll(
							mapOf(
								"hasChapters" to overview.chapters.isNotEmpty(),
								"hasWords" to (overview.totalWordCount > 0),
								"complete" to overview.complete,
								"wordCount" to formatCount(locale, overview.totalWordCount),
								"chapterCount" to overview.chapters.size,
								"sceneCount" to overview.sceneCount,
								"readingTime" to readingTime(locale, overview.readingTimeMinutes),
							)
						)
						// A scene that failed to load would otherwise be pinned in the browser until an edit.
						if (overview.complete) etag?.let { call.applyRevalidationHeaders(it) }
						HttpStatusCode.OK to MustacheContent("story.mustache", model)
					}

					is StoryResult.ProjectNotFound -> HttpStatusCode.NotFound to null

					is StoryResult.Error -> HttpStatusCode.InternalServerError to call.storyErrorContent(result.message)
				}

				if (content == null) {
					call.respond(status)
				} else {
					call.respond(status, content)
				}
			}

			hx.post("/publish") {
				val session = call.sessions.requireUser()
				val projectNameParam = call.parameters["projectName"]

				if (projectNameParam.isNullOrBlank()) {
					call.respond(HttpStatusCode.BadRequest)
					return@post
				}

				val project = projectsRepository.findProjectByUrlSegment(session.userId, projectNameParam)
				if (project == null) {
					call.respond(HttpStatusCode.NotFound)
					return@post
				}

				val projectId = ProjectId(project.uuid)
				val projectNameForUrl = ProjectName.projectSegment(project.name, project.uuid)
				val isCurrentlyPublished = projectAccessRepository.isPublished(session.userId, projectId)

				val (newIsPublished, toastMessage, toastType) = if (isCurrentlyPublished) {
					// Unpublish: delete only the public access record
					projectAccessRepository.unpublish(session.userId, projectId)
					Triple(false, call.msg("story_toast_unpublished"), Toast.Info)
				} else {
					// Publish: create public access record
					projectAccessRepository.publish(session.userId, projectId)
					Triple(true, call.msg("story_toast_published"), Toast.Success)
				}

				// Check if any access exists (public or private)
				val hasAnyAccess = projectAccessRepository.hasAnyAccess(session.userId, projectId)
				val accessEntries = projectAccessRepository.getPrivateAccessEntries(session.userId, projectId)

				// Build the public URL if any access exists
				val publicUrl = if (hasAnyAccess) {
					val account = accountsRepository.getAccount(session.userId)
					if (account.pen_name != null) {
						call.constructPublicUrl(account.pen_name, project.name, project.uuid)
					} else {
						""
					}
				} else {
					""
				}

				// Render the partial with updated state
				val model = call.withDefaults(
					mapOf(
						"projectNameForUrl" to projectNameForUrl,
						"isPublished" to newIsPublished,
						"hasAnyAccess" to hasAnyAccess,
						"publicUrl" to publicUrl,
						"accessEntries" to accessEntries,
						"hasAccessEntries" to accessEntries.isNotEmpty()
					)
				)

				// Publishing is what makes the Kudos panel relevant, so it swaps in out of band.
				val kudosPanelHtml = projectsRepository.findProjectRowId(session.userId, projectId)?.let { numericId ->
					model.putAll(call.kudosPanelModel(storyKudosRepository, numericId, newIsPublished, model))
					model["kudosPanelOob"] = true
					renderTemplate("partials/story-kudos-panel.mustache", model)
				}.orEmpty()

				respondHtmlWithToast(
					content = renderTemplate("partials/story-publish.mustache", model) + kudosPanelHtml,
					message = toastMessage,
					toast = toastType
				)
			}

			hx.post("/kudos-enabled") {
				val session = call.sessions.requireUser()
				val projectNameParam = call.parameters["projectName"]
				if (projectNameParam.isNullOrBlank()) {
					call.respond(HttpStatusCode.BadRequest)
					return@post
				}

				val project = projectsRepository.findProjectByUrlSegment(session.userId, projectNameParam)
				val numericProjectId = project?.let {
					projectsRepository.findProjectRowId(session.userId, ProjectId(it.uuid))
				}
				if (project == null || numericProjectId == null) {
					call.respond(HttpStatusCode.NotFound)
					return@post
				}

				val enabled = call.receiveParameters()["enabled"] == "true"
				storyKudosRepository.setEnabled(numericProjectId, enabled)

				val model = call.withDefaults(
					mapOf("projectNameForUrl" to ProjectName.projectSegment(project.name, project.uuid))
				)
				val isPublished = projectAccessRepository.isPublished(session.userId, ProjectId(project.uuid))
				model.putAll(call.kudosPanelModel(storyKudosRepository, numericProjectId, isPublished, model))
				call.respond(MustacheContent("partials/story-kudos-panel.mustache", model))
			}

			// An age warning in front of the published story and its private shares.
			hx.post("/mature-warning") {
				val session = call.sessions.requireUser()
				val project = call.parameters["projectName"]
					?.takeIf { it.isNotBlank() }
					?.let { projectsRepository.findProjectByUrlSegment(session.userId, it) }
				val numericProjectId = project?.let {
					projectsRepository.findProjectRowId(session.userId, ProjectId(it.uuid))
				}
				if (project == null || numericProjectId == null) {
					call.respond(HttpStatusCode.NotFound)
					return@post
				}

				storyMatureWarningRepository.setOn(numericProjectId, call.receiveParameters()["mature"] == "true")

				val model = call.withDefaults(
					mapOf(
						"projectNameForUrl" to ProjectName.projectSegment(project.name, project.uuid),
						"matureWarningSetting" to storyMatureWarningRepository.isOn(numericProjectId),
					)
				)
				call.respond(MustacheContent("partials/story-mature-warning.mustache", model))
			}

			hx.get("/share-dialog") {
				val session = call.sessions.requireUser()
				val projectNameParam = call.parameters["projectName"]

				if (projectNameParam.isNullOrBlank()) {
					call.respond(HttpStatusCode.BadRequest)
					return@get
				}

				val project = projectsRepository.findProjectByUrlSegment(session.userId, projectNameParam)
				if (project == null) {
					call.respond(HttpStatusCode.NotFound)
					return@get
				}

				val hierarchyResult =
					storyRendererService.getSceneHierarchy(session.asOwner, ProjectId(project.uuid))
				// A failed tree load must not render as an innocent empty tree: with the limit
				// toggle on, an empty tree pins the submit button disabled with no explanation.
				val scenes = when (hierarchyResult) {
					is StoryResult.Success -> hierarchyResult.value.scenes
					else -> {
						respondHtmlWithToast(
							content = "",
							message = call.msg("story_share_dialog_scenes_failed"),
							toast = Toast.Error,
						)
						return@get
					}
				}

				// Get tomorrow's date as minimum date for the date picker
				val tomorrow = java.time.LocalDate.now().plusDays(1)
				val minDate = tomorrow.format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)

				val model = call.withDefaults(
					mapOf(
						"projectNameForUrl" to ProjectName.projectSegment(project.name, project.uuid),
						"minDate" to minDate,
						"sceneTree" to sceneTreeModel(scenes),
						"sceneCount" to scenes.count { it.isScene },
					)
				)

				call.respond(MustacheContent("partials/share-dialog.mustache", model))
			}

			hx.get("/publish-warning") {
				val projectNameParam = call.parameters["projectName"]

				if (projectNameParam.isNullOrBlank()) {
					call.respond(HttpStatusCode.BadRequest)
					return@get
				}

				val model = call.withDefaults(
					mapOf(
						"projectNameForUrl" to projectNameParam
					)
				)

				call.respond(MustacheContent("partials/publish-warning-dialog.mustache", model))
			}

			hx.post("/access") {
				val session = call.sessions.requireUser()
				val projectNameParam = call.parameters["projectName"]

				if (projectNameParam.isNullOrBlank()) {
					call.respond(HttpStatusCode.BadRequest)
					return@post
				}

				val formParams = call.receiveParameters()
				val password = formParams["password"]
				val expiresAt = formParams["expiresAt"]?.ifBlank { null }
				// Null means the entire story; a checked limit box always produces a set, and
				// the repository rejects an empty one rather than widening it.
				val sceneIds: Set<Int>? = if (formParams["limitScenes"] != null) {
					formParams.getAll("sceneIds")?.mapNotNull { it.toIntOrNull() }?.toSet() ?: emptySet()
				} else {
					null
				}

				if (password.isNullOrBlank()) {
					call.respond(HttpStatusCode.BadRequest)
					return@post
				}

				val project = projectsRepository.findProjectByUrlSegment(session.userId, projectNameParam)
				if (project == null) {
					call.respond(HttpStatusCode.NotFound)
					return@post
				}

				val projectId = ProjectId(project.uuid)
				val projectNameForUrl = ProjectName.projectSegment(project.name, project.uuid)

				// Form expiresAt is a date (YYYY-MM-DD); treat the boundary as end-of-day UTC.
				val expiresAtInstant = expiresAt?.let {
					kotlin.time.Instant.parse("${it}T23:59:59Z")
				}

				val createResult = projectAccessRepository.createPrivateAccess(
					userId = session.userId,
					projectUuid = projectId,
					password = password,
					expiresAt = expiresAtInstant,
					sceneIds = sceneIds,
				)

				// Return updated publish section
				val isPublished = projectAccessRepository.isPublished(session.userId, projectId)
				val hasAnyAccess = projectAccessRepository.hasAnyAccess(session.userId, projectId)
				val accessEntries = projectAccessRepository.getPrivateAccessEntries(session.userId, projectId)

				val publicUrl = if (hasAnyAccess) {
					val account = accountsRepository.getAccount(session.userId)
					if (account.pen_name != null) {
						call.constructPublicUrl(account.pen_name, project.name, project.uuid)
					} else ""
				} else ""

				val model = call.withDefaults(
					mapOf(
						"projectNameForUrl" to projectNameForUrl,
						"isPublished" to isPublished,
						"hasAnyAccess" to hasAnyAccess,
						"publicUrl" to publicUrl,
						"accessEntries" to accessEntries,
						"hasAccessEntries" to accessEntries.isNotEmpty()
					)
				)

				// Single respond after the when: responding from inside an exhaustive
				// when's branches trips Ktor's pipeline-subject ClassCastException.
				// The dialog is cleared via OOB swap only on success; a failure leaves
				// it open with the author's scene selection intact.
				val publishHtml = renderTemplate("partials/story-publish.mustache", model)
				val closeDialog = """<div id="share-dialog-container" hx-swap-oob="innerHTML"></div>"""
				val (content, toastMessage, toastType) = when (createResult) {
					is ServerResult.Failure -> Triple(
						publishHtml,
						createResult.displayMessageText(call, R("api_error_unknown")),
						Toast.Error,
					)

					is ServerResult.Success -> Triple(
						publishHtml + closeDialog,
						call.msg("story_toast_access_created"),
						Toast.Success,
					)
				}
				respondHtmlWithToast(
					content = content,
					message = toastMessage,
					toast = toastType
				)
			}

			hx.delete("/access/{accessId}") {
				val session = call.sessions.requireUser()
				val projectNameParam = call.parameters["projectName"]
				val accessIdStr = call.parameters["accessId"]

				if (projectNameParam.isNullOrBlank() || accessIdStr.isNullOrBlank()) {
					call.respond(HttpStatusCode.BadRequest)
					return@delete
				}

				val project = projectsRepository.findProjectByUrlSegment(session.userId, projectNameParam)
				if (project == null) {
					call.respond(HttpStatusCode.NotFound)
					return@delete
				}

				val projectId = ProjectId(project.uuid)
				val projectNameForUrl = ProjectName.projectSegment(project.name, project.uuid)
				val accessId = accessIdStr.toLongOrNull()

				if (accessId == null) {
					call.respond(HttpStatusCode.BadRequest)
					return@delete
				}

				val deleted = projectAccessRepository.deleteAccessById(session.userId, projectId, accessId)
				if (!deleted) {
					call.respond(HttpStatusCode.NotFound)
					return@delete
				}

				// Return updated publish section
				val isPublished = projectAccessRepository.isPublished(session.userId, projectId)
				val hasAnyAccess = projectAccessRepository.hasAnyAccess(session.userId, projectId)
				val accessEntries = projectAccessRepository.getPrivateAccessEntries(session.userId, projectId)

				val publicUrl = if (hasAnyAccess) {
					val account = accountsRepository.getAccount(session.userId)
					if (account.pen_name != null) {
						call.constructPublicUrl(account.pen_name, project.name, project.uuid)
					} else ""
				} else ""

				val model = call.withDefaults(
					mapOf(
						"projectNameForUrl" to projectNameForUrl,
						"isPublished" to isPublished,
						"hasAnyAccess" to hasAnyAccess,
						"publicUrl" to publicUrl,
						"accessEntries" to accessEntries,
						"hasAccessEntries" to accessEntries.isNotEmpty()
					)
				)

				respondTemplateWithToast(
					templatePath = "partials/story-publish.mustache",
					model = model,
					message = call.msg("story_toast_access_deleted"),
					toast = Toast.Info
				)
			}
		}
	}
}

/** [count] in the viewer's digit grouping, as both story pages show it. */
internal fun formatCount(locale: Locale, count: Number): String = NumberFormat.getIntegerInstance(locale).format(count)

/** [minutes] as "42 min", "3 h" or "3 h 5 min". */
internal fun readingTime(locale: Locale, minutes: Int): String = when {
	minutes < 60 -> localizedMsg(locale, "story_reading_minutes", minutes)
	minutes % 60 == 0 -> localizedMsg(locale, "story_reading_whole_hours", minutes / 60)
	else -> localizedMsg(locale, "story_reading_hours", minutes / 60, minutes % 60)
}

/**
 * Builds a fixed 30-slot (oldest→newest) per-day bar model for the reader trend
 * graph: heights are scaled 0–100 against the busiest day, with zero-filled gaps so
 * quiet days still render a baseline.
 */
private fun buildReaderBars(daily: List<ReaderDay>, now: Instant): List<Map<String, Any>> {
	val byDay = daily.groupBy { it.day.truncateToUtcDay() }.mapValues { (_, rows) -> rows.sumOf { it.count } }
	val today = now.truncateToUtcDay()
	val days = (29 downTo 0).map { today - it.days }
	val counts = days.map { byDay[it] ?: 0L }
	val max = counts.maxOrNull() ?: 0L

	return days.zip(counts).map { (day, count) ->
		mapOf(
			"height" to if (max > 0) ((count * 100) / max).toInt() else 0,
			// Buckets are UTC-day floored, so label them in UTC too.
			"label" to "${formatInstant(day, "MMM dd", ZoneOffset.UTC)}: $count",
		)
	}
}

/** The author-only address of image [imageId] in the story at [projectNameForUrl]. */
internal fun authorImageUrl(projectNameForUrl: String, imageId: Int): String =
	"/story/$projectNameForUrl/image/$imageId"

internal suspend fun resolveAuthorImages(html: String, projectNameForUrl: String): String =
	StoryImageLinks.resolve(html) { imageId -> authorImageUrl(projectNameForUrl, imageId) }

/** The story error page for [message], built on [model] when the page already has one. */
internal suspend fun ApplicationCall.storyErrorContent(
	message: String,
	model: MutableMap<String, Any>? = null,
): MustacheContent {
	val page = model ?: withDefaults(mapOf("page_stylesheet" to "/assets/css/story.css"))
	page["errorMessage"] = message
	return MustacheContent("storyerror.mustache", page)
}

fun ApplicationCall.constructPublicUrl(penName: String, projectName: String, projectUuid: String): String {
	return buildPublicUrl(
		scheme = request.origin.scheme,
		host = request.host(),
		port = request.port(),
		penName = penName,
		projectName = projectName,
		projectUuid = projectUuid
	)
}

fun buildPublicUrl(
	scheme: String,
	host: String,
	port: Int,
	penName: String,
	projectName: String,
	projectUuid: String
): String {
	val penNameForUrl = ProjectName.penNameForUrl(penName)
	val projectNameForUrl = ProjectName.projectSegment(projectName, projectUuid)
	return if (port == 80 || port == 443) {
		"$scheme://$host/a/$penNameForUrl/$projectNameForUrl"
	} else {
		"$scheme://$host:$port/a/$penNameForUrl/$projectNameForUrl"
	}
}
