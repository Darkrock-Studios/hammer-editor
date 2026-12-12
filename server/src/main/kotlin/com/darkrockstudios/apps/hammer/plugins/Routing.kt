package com.darkrockstudios.apps.hammer.plugins

import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.account.accountRoutes
import com.darkrockstudios.apps.hammer.admin.adminRoutes
import com.darkrockstudios.apps.hammer.base.http.API_ROUTE_PREFIX
import com.darkrockstudios.apps.hammer.frontend.frontend
import com.darkrockstudios.apps.hammer.health.healthRoutes
import com.darkrockstudios.apps.hammer.plugin.installPluginRoutes
import com.darkrockstudios.apps.hammer.project.projectRoutes
import com.darkrockstudios.apps.hammer.projects.projectsRoutes
import com.darkrockstudios.apps.hammer.services.servicesRoutes
import com.darkrockstudios.apps.hammer.storyideas.ideasRoutes
import com.darkrockstudios.apps.hammer.plugins.R
import com.darkrockstudios.apps.hammer.plugins.t
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Application.configureRouting(serverConfig: ServerConfig = ServerConfig()) {
	val logger = log
	routing {
		frontend()
		installPluginRoutes()
		route(API_ROUTE_PREFIX) {
			accountRoutes()
			projectsRoutes()
			ideasRoutes()
			projectRoutes(logger)
			adminRoutes()
			servicesRoutes(serverConfig.languageToolEnabled)
			healthRoutes()
			teapot()
		}
	}
}

private fun Route.teapot() {
	get("/teapot") {
		call.respondText(
			"I'm a little Tea Pot [${call.t(R("language"))}]",
			status = HttpStatusCode.fromValue(418)
		)
	}
}