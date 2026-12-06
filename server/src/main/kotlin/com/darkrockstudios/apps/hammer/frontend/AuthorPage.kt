package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.account.PortraitService
import com.darkrockstudios.apps.hammer.frontend.utils.ProjectName
import com.darkrockstudios.apps.hammer.frontend.utils.applyRevalidationHeaders
import com.darkrockstudios.apps.hammer.frontend.utils.matchesETag
import com.darkrockstudios.apps.hammer.frontend.utils.msg
import com.darkrockstudios.apps.hammer.frontend.utils.authorProfileJsonLd
import com.darkrockstudios.apps.hammer.frontend.utils.canonicalUrl
import com.darkrockstudios.apps.hammer.frontend.utils.metaDescription
import com.darkrockstudios.apps.hammer.frontend.utils.resolveByPenName
import com.darkrockstudios.apps.hammer.project.access.ProjectAccessRepository
import com.darkrockstudios.apps.hammer.story.StoryMatureWarningRepository
import com.darkrockstudios.apps.hammer.utilities.MarkdownRenderer
import io.ktor.http.*
import io.ktor.server.application.ApplicationCall
import io.ktor.server.mustache.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.time.toJavaInstant

fun Route.authorPage(
	accountsRepository: AccountsRepository,
	projectAccessRepository: ProjectAccessRepository,
	markdownRenderer: MarkdownRenderer,
	serverConfig: ServerConfig,
	storyMatureWarningRepository: StoryMatureWarningRepository,
	portraitService: PortraitService,
) {
	route("/a/{penName}") {
		// The author's portrait, public wherever the author page is.
		get("/portrait") {
			val account = call.parameters["penName"]?.takeIf { it.isNotBlank() }
				?.let { name -> resolveByPenName(name) { accountsRepository.findAccountByPenName(it) } }
				?.takeIf { it.pen_name != null }
			if (account == null) {
				call.respond(HttpStatusCode.NotFound)
				return@get
			}
			call.applyRobotsTag(indexable = account.community_member)
			call.respondPortrait(portraitService, account.id)
		}

		get {
			val penNameParam = call.parameters["penName"]

			if (penNameParam.isNullOrBlank()) {
				call.respond(HttpStatusCode.NotFound)
				return@get
			}

			// Resolve the account from the pen-name segment (verbatim, then dashes as spaces).
			val account = resolveByPenName(penNameParam) { accountsRepository.findAccountByPenName(it) }
			val penName = account?.pen_name
			if (account == null || penName == null) {
				call.respond(HttpStatusCode.NotFound)
				return@get
			}
			val penNameForUrl = ProjectName.penNameForUrl(penName)

			// Only surface author pages of community participants to search indexes.
			call.applyRobotsTag(indexable = account.community_member)

			// Get published stories for this author
			val stories = projectAccessRepository.getPublishedStoriesByPenName(penName)
			val mature = storyMatureWarningRepository.flaggedAmong(stories.map { it.projectUuid })

			// Render bio markdown to sanitized HTML
			val bioHtml = account.bio?.let { markdownRenderer.markdownToSafeHtml(it, escapeHtml = true) }
			val portraitUrl = portraitService.version(account.id)?.let { authorPortraitUrl(penNameForUrl, it) }

			// Format stories for the template
			val dateFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy")
			val formattedStories = stories.map { story ->
				val formattedDate = try {
					dateFormatter.format(story.publishedAt.toJavaInstant().atZone(ZoneId.systemDefault()))
				} catch (_: Exception) {
					story.publishedAt.toString()
				}

				mapOf(
					"name" to story.projectName,
					"urlName" to ProjectName.projectSegment(story.projectName, story.projectUuid),
					"urlPenName" to penNameForUrl,
					"publishedAt" to formattedDate,
					"isMature" to (story.projectUuid.lowercase() in mature),
				)
			}

			val model = call.withDefaults(
				mapOf(
					"page_stylesheet" to "/assets/css/author.css",
					"title" to "$penName — Hammer",
					"ogType" to "profile",
					// Dynamic card only when the OG route would actually serve it (community author);
					// otherwise the static fallback, so the share preview is never a broken 404.
					"ogImage" to if (serverConfig.richLinkPreviews && account.community_member) {
						call.canonicalUrl("/og/a/${account.id}.png")
					} else {
						call.canonicalUrl("/assets/images/og-author.png")
					},
					"penName" to penName,
					"penInitial" to ProjectName.penInitial(penName),
					"urlPenName" to penNameForUrl,
					"bio" to (account.bio ?: ""),
					"bioHtml" to (bioHtml ?: ""),
					"portraitUrl" to (portraitUrl ?: ""),
					"portraitAlt" to call.msg("author_portrait_alt", penName),
					"stories" to formattedStories,
					"hasStories" to stories.isNotEmpty(),
					"storyCount" to stories.size
				)
			)
			metaDescription(account.bio)?.let { model["metaDescription"] = it }
			// Structured data only for indexable (community) authors.
			if (account.community_member) {
				model["jsonLd"] = authorProfileJsonLd(
					name = penName,
					url = call.canonicalUrl("/a/$penNameForUrl"),
					description = metaDescription(account.bio),
				)
			}
			call.respond(MustacheContent("author.mustache", model))
		}
	}
}

/** An author's portrait, as their avatar links it. [version] changes with the portrait. */
internal fun authorPortraitUrl(penNameForUrl: String, version: Long): String =
	"/a/$penNameForUrl/portrait?v=$version"

/**
 * Serves [userId]'s portrait, or 404 when there is none. Revalidated on every use, so a removed or
 * replaced portrait is not served from a cache; a client holding the current one is answered 304
 * without loading the image.
 */
internal suspend fun ApplicationCall.respondPortrait(portraitService: PortraitService, userId: Long) {
	val version = portraitService.version(userId)
	if (version == null) {
		respond(HttpStatusCode.NotFound)
		return
	}
	val etag = "W/\"$version\""
	if (matchesETag(etag)) {
		applyRevalidationHeaders(etag)
		respond(HttpStatusCode.NotModified)
		return
	}
	val portrait = portraitService.portrait(userId)
	if (portrait == null) {
		respond(HttpStatusCode.NotFound)
		return
	}
	applyRevalidationHeaders("W/\"${portrait.updated.toEpochMilliseconds()}\"")
	respondBytes(portrait.image, ContentType.parse(portrait.content_type))
}
