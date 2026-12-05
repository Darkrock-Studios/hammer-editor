package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.account.AccountDeletionUseCase
import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.account.SortDirection
import com.darkrockstudios.apps.hammer.account.UserSortField
import com.darkrockstudios.apps.hammer.account.mfa.MfaRepository
import com.darkrockstudios.apps.hammer.admin.AdminServerConfig
import com.darkrockstudios.apps.hammer.admin.ConfigRepository
import com.darkrockstudios.apps.hammer.admin.WhiteListRepository
import com.darkrockstudios.apps.hammer.email.EmailService
import com.darkrockstudios.apps.hammer.frontend.admin.*
import com.darkrockstudios.apps.hammer.frontend.utils.Toast
import com.darkrockstudios.apps.hammer.frontend.utils.adminOnly
import com.darkrockstudios.apps.hammer.frontend.utils.formatInstant
import com.darkrockstudios.apps.hammer.frontend.utils.formatSyncDate
import com.darkrockstudios.apps.hammer.frontend.utils.msg
import com.darkrockstudios.apps.hammer.frontend.utils.requireUser
import com.darkrockstudios.apps.hammer.frontend.utils.respondHtmlWithToast
import com.darkrockstudios.apps.hammer.frontend.utils.respondToast
import com.darkrockstudios.apps.hammer.plugin.installPluginAdminRoutes
import com.darkrockstudios.apps.hammer.projects.ProjectsRepository
import com.darkrockstudios.apps.hammer.utilities.ResUtils
import io.ktor.htmx.*
import io.ktor.server.application.*
import io.ktor.server.htmx.*
import io.ktor.server.mustache.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sessions.sessions
import io.ktor.http.HttpStatusCode
import kotlin.math.ceil

fun Route.adminPage(
	whiteListRepository: WhiteListRepository,
	configRepository: ConfigRepository,
	accountsRepository: AccountsRepository,
	projectsRepository: ProjectsRepository,
	accountDeletionUseCase: AccountDeletionUseCase,
	mfaRepository: MfaRepository,
	serverConfig: ServerConfig,
	emailService: EmailService?,
	metricsRepository: com.darkrockstudios.apps.hammer.monitoring.MetricsRepository,
	errorRepository: com.darkrockstudios.apps.hammer.monitoring.ErrorRepository,
	securityRepository: com.darkrockstudios.apps.hammer.monitoring.SecurityRepository,
	userActivityRepository: com.darkrockstudios.apps.hammer.monitoring.UserActivityRepository,
	storyReaderRepository: com.darkrockstudios.apps.hammer.monitoring.StoryReaderRepository,
	reviewStatsRepository: com.darkrockstudios.apps.hammer.monitoring.ReviewStatsRepository,
	recurringTaskRegistry: com.darkrockstudios.apps.hammer.scheduling.RecurringTaskRegistry,
	healthService: com.darkrockstudios.apps.hammer.health.HealthService,
	projectsSyncManager: com.darkrockstudios.apps.hammer.syncsessionmanager.SyncSessionManager<Long, com.darkrockstudios.apps.hammer.projects.ProjectsSynchronizationSession>,
	projectSyncManager: com.darkrockstudios.apps.hammer.syncsessionmanager.SyncSessionManager<*, com.darkrockstudios.apps.hammer.project.ProjectSynchronizationSession>,
	clock: kotlin.time.Clock,
	languageToolStatsRepository: com.darkrockstudios.apps.hammer.monitoring.LanguageToolStatsRepository? = null,
) {
	val emailFeatureEnabled = serverConfig.emailProviderType != null

	adminOnly {
		route("/admin") {
			adminSettingsPage(configRepository)
			adminMonitoringPages(
				metricsRepository, configRepository, errorRepository, securityRepository,
				userActivityRepository, storyReaderRepository, reviewStatsRepository, recurringTaskRegistry, healthService,
				projectsSyncManager, projectSyncManager, clock,
				languageToolStatsRepository.takeIf { serverConfig.languageToolEnabled },
			)
			adminAllowedUsersPage()
			adminUsersPage()
			whiteListRoutes(whiteListRepository, clock)
			serverSettingsRoutes(configRepository)
			if (serverConfig.languageToolEnabled) adminGrammarPage(configRepository)
			usersRoutes(accountsRepository, projectsRepository, accountDeletionUseCase, mfaRepository)
			if (emailFeatureEnabled && emailService != null) {
				adminEmailPage(configRepository, emailService, serverConfig)
				emailSettingsRoutes(configRepository, emailService)
			}
			installPluginAdminRoutes()
		}
	}
}

// GET /admin - Server Settings page (default)
private fun Route.adminSettingsPage(
	configRepository: ConfigRepository,
) {
	get {
		val configuredDefaultLocale = configRepository.get(AdminServerConfig.DEFAULT_LOCALE)
		val availableLocales = ResUtils.getTranslatedLocales().map { lc ->
			mapOf(
				"tag" to lc.toLanguageTag(),
				"label" to lc.getDisplayName(lc),
				"selected" to (lc.toLanguageTag() == configuredDefaultLocale)
			)
		}

		val mon = configRepository.get(AdminServerConfig.MONITORING_CONFIG)
		val model = mapOf(
			"page_stylesheet" to "/assets/css/admin.css",
			"page_stylesheets" to listOf(
				"/assets/css/vendor/hammer-markdown-editor.css",
				"/assets/css/markdown-editor.css",
			),
			"page_pre_scripts" to listOf(
				"/assets/js/markdown-format-logic.js",
				"/assets/js/vendor/hammer-markdown-editor.js",
				"/assets/js/markdown-editor.js",
			),
			"activeSettings" to true,
			"activeAllowedUsers" to false,
			"activeUsers" to false,
			"activeEmail" to false,
			"contactEmail" to configRepository.get(AdminServerConfig.CONTACT_EMAIL),
			"serverMessage" to configRepository.get(AdminServerConfig.SERVER_MESSAGE),
			"aboutServer" to configRepository.get(AdminServerConfig.ABOUT_SERVER),
			"serverName" to configRepository.get(AdminServerConfig.SERVER_NAME),
			"serverTagline" to configRepository.get(AdminServerConfig.SERVER_TAGLINE),
			"defaultLocale" to configuredDefaultLocale,
			"availableLocales" to availableLocales,
			"monEnabled" to mon.enabled,
			"monTrackApiMetrics" to mon.trackApiMetrics,
			"monTrackErrors" to mon.trackErrors,
			"monTrackLoginAttempts" to mon.trackLoginAttempts,
			"monStoreLoginIp" to mon.storeLoginIp,
				"monTrackStoryReaders" to mon.trackStoryReaders,
"monMetricsRetention" to mon.metricsRetentionDays,
			"monErrorRetention" to mon.errorRetentionDays,
			"monLoginRetention" to mon.loginAttemptRetentionDays,
			"monAlertEmailEnabled" to mon.alertEmailEnabled,
			"monAlertEmail" to mon.alertEmail,
		)
		call.respond(MustacheContent("admin-settings.mustache", call.withDefaults(model)))
	}
}

// GET /admin/allowed-users - Allowed Users management page
private fun Route.adminAllowedUsersPage() {
	get("/allowed-users") {
		val model = mapOf(
			"page_stylesheet" to "/assets/css/admin.css",
			"activeSettings" to false,
			"activeAllowedUsers" to true,
			"activeUsers" to false,
			"activeEmail" to false,
		)
		call.respond(MustacheContent("admin-allowed-users.mustache", call.withDefaults(model)))
	}

	// Old bookmarks and links from the whitelist era.
	get("/whitelist") {
		call.respondRedirect("/admin/allowed-users", permanent = true)
	}
}

// GET /admin/users - User Management page
private fun Route.adminUsersPage() {
	get("/users") {
		val model = mapOf(
			"page_stylesheet" to "/assets/css/admin.css",
			"activeSettings" to false,
			"activeAllowedUsers" to false,
			"activeUsers" to true,
			"activeEmail" to false,
		)
		call.respond(MustacheContent("admin-users.mustache", call.withDefaults(model)))
	}
}

private fun Route.usersRoutes(
	accountsRepository: AccountsRepository,
	projectsRepository: ProjectsRepository,
	accountDeletionUseCase: AccountDeletionUseCase,
	mfaRepository: MfaRepository,
) {
	route("/users") {
		usersFragment(accountsRepository, projectsRepository, mfaRepository)

		hx.post("/reset-mfa") {
			val userId = call.receiveParameters()["userId"]?.toLongOrNull()
			val account = userId?.let { accountsRepository.getAccountOrNull(it) }
			if (account == null) {
				respondToast(call.msg("admin_users_reset_mfa_failed"), Toast.Error, HttpStatusCode.BadRequest)
				return@post
			}

			mfaRepository.resetAll(account.id)
			accountsRepository.forceLogout(account.email)
			call.application.log.info("Admin ${call.sessions.requireUser().userId} reset MFA for user ${account.id}")
			respondHtmlWithToast(content = "", message = call.msg("admin_users_reset_mfa_done", account.email))
		}

		hx.post("/restore") {
			val userId = call.receiveParameters()["userId"]?.toLongOrNull()
			if (userId == null) {
				call.respond(io.ktor.http.HttpStatusCode.BadRequest, "")
				return@post
			}

			if (accountDeletionUseCase.restore(userId)) {
				call.response.header(HxResponseHeaders.Refresh, "true")
				call.respond(io.ktor.http.HttpStatusCode.OK, "")
			} else {
				// The account was already hard-deleted; a refresh would lose the toast.
				respondToast(call.msg("admin_users_restore_failed"), Toast.Error)
			}
		}
	}
}

private fun Route.usersFragment(
	accountsRepository: AccountsRepository,
	projectsRepository: ProjectsRepository,
	mfaRepository: MfaRepository,
) {
	hx.get("/user-fragment") {
		val model = getUsersModel(call, accountsRepository, projectsRepository, mfaRepository)
		call.respond(MustacheContent("partials/users.mustache", model))
	}
}

private suspend fun getUsersModel(
	call: ApplicationCall,
	accountsRepository: AccountsRepository,
	projectsRepository: ProjectsRepository,
	mfaRepository: MfaRepository,
	page: Int? = null,
	sortBy: UserSortField? = null,
	sortDirection: SortDirection? = null
): MutableMap<String, Any> {
	val queryPage = call.request.queryParameters["page"]?.toIntOrNull()
	val actualPage = page ?: queryPage ?: 0

	val querySortBy = call.request.queryParameters["sortBy"]?.let { UserSortField.fromString(it) }
	val actualSortBy = sortBy ?: querySortBy ?: UserSortField.CREATED

	val querySortDirection = call.request.queryParameters["sortDirection"]?.let { SortDirection.fromString(it) }
	val actualSortDirection = sortDirection ?: querySortDirection ?: SortDirection.DESCENDING

	val pageSize = 10
	val totalCount = accountsRepository.numAccounts()
	val totalPages = ceil(totalCount.toDouble() / pageSize).toInt()
	val currentPage = if (totalPages > 0) actualPage.coerceIn(0, totalPages - 1) else 0

	val accounts = accountsRepository.getAccountsPaginated(currentPage, pageSize, actualSortBy, actualSortDirection)
	val usersList = accounts.map { account ->
		mutableMapOf<String, Any?>(
			"id" to account.id,
			"email" to account.email,
			"created" to formatDate(account.created),
			"lastSync" to (formatLastSync(account.most_recent_sync) ?: call.msg("admin_users_last_sync_never")),
			"penName" to account.pen_name,
			"hasPenName" to (account.pen_name != null),
			"projectCount" to account.project_count,
			"pendingDeletion" to (account.deleted_at != null),
			"hasMfa" to mfaRepository.hasMfa(account.id),
		)
	}

	val users = mutableMapOf<String, Any>()
	users["items"] = usersList
	users["currentPage"] = currentPage
	users["currentPageDisplay"] = currentPage + 1
	users["totalPages"] = totalPages
	users["hasNextPage"] = currentPage < totalPages - 1
	users["hasPrevPage"] = currentPage > 0
	users["nextPage"] = currentPage + 1
	users["prevPage"] = currentPage - 1
	users["sortBy"] = actualSortBy.value
	users["sortDirection"] = actualSortDirection.value
	users["sortByCreated"] = (actualSortBy == UserSortField.CREATED)
	users["sortByLastSync"] = (actualSortBy == UserSortField.LAST_SYNC)
	users["sortByProjectCount"] = (actualSortBy == UserSortField.PROJECT_COUNT)
	users["sortAscending"] = (actualSortDirection == SortDirection.ASCENDING)
	users["sortDescending"] = (actualSortDirection == SortDirection.DESCENDING)

	val model = call.withDefaults()
	model["users"] = users

	return model
}

private fun formatDate(instant: kotlin.time.Instant): String {
	return formatInstant(instant, "MMM dd, yyyy")
}

private fun formatLastSync(instant: kotlin.time.Instant?): String? {
	if (instant == null) return null
	return formatSyncDate(instant).ifEmpty { null }
}

private const val SERVER_NAME_MAX = 80
private const val SERVER_TAGLINE_MAX = 280
private const val SERVER_ABOUT_MAX = 4096

private fun Route.serverSettingsRoutes(configRepository: ConfigRepository) {
	hx.post("/settings") {
		val params = call.receiveParameters()
		val contact = params["contact"]?.trim().orEmpty()
		val message = params["message"]?.trim().orEmpty()
		val about = params["about"]?.trim().orEmpty()
		if (about.length > SERVER_ABOUT_MAX) {
			respondToast(
				call.msg("admin_serversettings_about_too_long", SERVER_ABOUT_MAX),
				Toast.Error,
				HttpStatusCode.BadRequest,
			)
			return@post
		}
		val name = params["name"]?.trim().orEmpty().take(SERVER_NAME_MAX)
		val tagline = params["tagline"]?.trim().orEmpty().take(SERVER_TAGLINE_MAX)
		val defaultLocale = params["defaultLocale"]?.trim().orEmpty()

		configRepository.set(AdminServerConfig.CONTACT_EMAIL, contact)
		configRepository.set(AdminServerConfig.SERVER_MESSAGE, message)
		configRepository.set(AdminServerConfig.ABOUT_SERVER, about)
		configRepository.set(AdminServerConfig.SERVER_NAME, name)
		configRepository.set(AdminServerConfig.SERVER_TAGLINE, tagline)
		if (defaultLocale.isNotEmpty()) {
			configRepository.set(AdminServerConfig.DEFAULT_LOCALE, defaultLocale)
		}

		// Monitoring config. Checkboxes only POST when checked, so absence = false.
		val current = configRepository.get(AdminServerConfig.MONITORING_CONFIG)
		configRepository.set(
			AdminServerConfig.MONITORING_CONFIG,
			current.copy(
				enabled = params["monEnabled"] != null,
				trackApiMetrics = params["monTrackApiMetrics"] != null,
				trackErrors = params["monTrackErrors"] != null,
				trackLoginAttempts = params["monTrackLoginAttempts"] != null,
				trackStoryReaders = params["monTrackStoryReaders"] != null,
				storeLoginIp = params["monStoreLoginIp"] != null,
alertEmailEnabled = params["monAlertEmailEnabled"] != null,
				alertEmail = params["monAlertEmail"]?.trim().orEmpty(),
				metricsRetentionDays = params["monMetricsRetention"]?.toIntOrNull()?.coerceIn(1, 3650)
					?: current.metricsRetentionDays,
				errorRetentionDays = params["monErrorRetention"]?.toIntOrNull()?.coerceIn(1, 3650)
					?: current.errorRetentionDays,
				loginAttemptRetentionDays = params["monLoginRetention"]?.toIntOrNull()?.coerceIn(1, 3650)
					?: current.loginAttemptRetentionDays,
			),
		)

		call.response.header(HxResponseHeaders.Refresh, "true")
		call.respond(io.ktor.http.HttpStatusCode.OK, "")
	}
}
