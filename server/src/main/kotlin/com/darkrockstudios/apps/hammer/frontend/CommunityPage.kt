package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.account.PortraitService
import com.darkrockstudios.apps.hammer.project.access.ProjectAccessRepository
import com.darkrockstudios.apps.hammer.story.StoryMatureWarningRepository
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Route.communityPage(
	projectAccessRepository: ProjectAccessRepository,
	accountsRepository: AccountsRepository,
	portraitService: PortraitService,
	serverConfig: ServerConfig,
	storyMatureWarningRepository: StoryMatureWarningRepository,
) {
	route("/community") {
		authorsPage(accountsRepository, portraitService, serverConfig)
		feedPage(projectAccessRepository, serverConfig, storyMatureWarningRepository)

		get { call.respondRedirect("/community/feed") }
	}
}