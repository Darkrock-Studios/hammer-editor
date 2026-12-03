package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.frontend.utils.msg
import com.darkrockstudios.apps.hammer.frontend.utils.requireUser
import io.ktor.server.application.ApplicationCall
import io.ktor.server.sessions.sessions

enum class DashboardTab(val href: String, val icon: String, val labelKey: String) {
	STORIES("/dashboard", "fa-solid fa-book-open", "dashboard_nav_stories"),
	ACCOUNT("/dashboard/account", "fa-solid fa-user", "dashboard_nav_account"),
	SECURITY("/dashboard/security", "fa-solid fa-shield-halved", "dashboard_nav_security"),
}

/** [withDefaults] plus what the dashboard nav and header partials render. */
suspend fun ApplicationCall.dashboardTabModel(
	active: DashboardTab,
	data: Map<String, Any> = emptyMap(),
): MutableMap<String, Any> {
	val model = withDefaults(data)
	model["title"] = msg(active.labelKey)
	model["isAdmin"] = sessions.requireUser().isAdmin
	model["dashboardTabs"] = DashboardTab.entries.map { tab ->
		mapOf(
			"href" to tab.href,
			"icon" to tab.icon,
			"label" to msg(tab.labelKey),
			"active" to (tab == active),
		)
	}
	return model
}
