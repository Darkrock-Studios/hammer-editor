package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.account.PortraitService
import com.darkrockstudios.apps.hammer.frontend.utils.ProjectName
import com.darkrockstudios.apps.hammer.frontend.utils.metaDescription
import com.darkrockstudios.apps.hammer.frontend.utils.msg
import io.ktor.http.*
import io.ktor.server.mustache.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlin.math.ceil

fun Route.authorsPage(
	accountsRepository: AccountsRepository,
	portraitService: PortraitService,
	serverConfig: ServerConfig
) {
	route("/authors") {
		get {
			// Only accessible if community is enabled
			if (!serverConfig.communityEnabled) {
				call.respond(HttpStatusCode.NotFound)
				return@get
			}

			val pageSize = 12
			val queryPage = call.request.queryParameters["page"]?.toIntOrNull() ?: 0

			val totalCount = accountsRepository.countCommunityAuthors()
			val totalPages = ceil(totalCount.toDouble() / pageSize).toInt()
			val currentPage = if (totalPages > 0) queryPage.coerceIn(0, totalPages - 1) else 0

			val authors = accountsRepository.getCommunityAuthors(currentPage, pageSize)

			val portraitVersions = portraitService.versions(authors.map { it.id })
			val authorsForTemplate = authors.map { author ->
				val penNameUrl = ProjectName.penNameForUrl(author.penName)
				mapOf(
					"penName" to author.penName,
					"penInitial" to ProjectName.penInitial(author.penName),
					"penNameUrl" to penNameUrl,
					"portraitUrl" to (portraitVersions[author.id]?.let { authorPortraitUrl(penNameUrl, it) } ?: ""),
					"hasBio" to !author.bio.isNullOrBlank(),
					"bioPreview" to metaDescription(author.bio, 150)
				)
			}

			val model = call.withDefaults(
				mapOf(
					"page_stylesheet" to "/assets/css/authors.css",
					"title" to "${call.msg("authors_page_title")} — Hammer",
					"metaDescription" to call.msg("authors_page_subtitle"),
					"authorsActive" to true,
					"authors" to authorsForTemplate,
					"hasAuthors" to authors.isNotEmpty(),
					"authorCount" to totalCount,
					"currentPage" to currentPage,
					"currentPageDisplay" to currentPage + 1,
					"totalPages" to totalPages,
					"hasNextPage" to (currentPage < (totalPages - 1)),
					"hasPrevPage" to (currentPage > 0),
					"nextPage" to currentPage + 1,
					"prevPage" to currentPage - 1,
					"isPaged" to (totalPages > 1)
				)
			)

			call.respond(MustacheContent("authors.mustache", model))
		}
	}
}
