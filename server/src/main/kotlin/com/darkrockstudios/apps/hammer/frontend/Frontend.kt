package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.ExtraLink
import com.darkrockstudios.apps.hammer.HammerLinks
import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.account.AccountDeletionUseCase
import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.account.BioService
import com.darkrockstudios.apps.hammer.account.isActive
import com.darkrockstudios.apps.hammer.account.PasswordResetRepository
import com.darkrockstudios.apps.hammer.account.PortraitService
import com.darkrockstudios.apps.hammer.account.RequestPasswordResetUseCase
import com.darkrockstudios.apps.hammer.account.PenNameUseCase
import com.darkrockstudios.apps.hammer.account.ReleasePenNameUseCase
import com.darkrockstudios.apps.hammer.admin.AdminServerConfig
import com.darkrockstudios.apps.hammer.admin.ConfigRepository
import com.darkrockstudios.apps.hammer.admin.WhiteListRepository
import com.darkrockstudios.apps.hammer.base.BuildMetadata
import com.darkrockstudios.apps.hammer.base.http.API_ROUTE_PREFIX
import com.darkrockstudios.apps.hammer.dependencyinjection.PROJECTS_SYNC_MANAGER
import com.darkrockstudios.apps.hammer.dependencyinjection.PROJECT_SYNC_MANAGER
import com.darkrockstudios.apps.hammer.email.EmailService
import com.darkrockstudios.apps.hammer.frontend.data.MatureAcceptedSession
import com.darkrockstudios.apps.hammer.frontend.data.PendingMfaSession
import com.darkrockstudios.apps.hammer.frontend.data.ShareAccessSession
import com.darkrockstudios.apps.hammer.frontend.data.UserSession
import com.darkrockstudios.apps.hammer.frontend.og.OgImageService
import com.darkrockstudios.apps.hammer.frontend.og.ogImageRoutes
import com.darkrockstudios.apps.hammer.frontend.utils.canonicalUrl
import com.darkrockstudios.apps.hammer.frontend.utils.SHARE_ACCESS_LIFETIME
import com.darkrockstudios.apps.hammer.frontend.utils.localizedMsg
import com.darkrockstudios.apps.hammer.frontend.utils.msg
import com.darkrockstudios.apps.hammer.frontend.utils.withMessages
import com.darkrockstudios.apps.hammer.kudos.StoryKudosRepository
import com.darkrockstudios.apps.hammer.story.StoryMatureWarningRepository
import com.darkrockstudios.apps.hammer.monitoring.ActivityType
import com.darkrockstudios.apps.hammer.monitoring.ErrorRepository
import com.darkrockstudios.apps.hammer.monitoring.MetricsRepository
import com.darkrockstudios.apps.hammer.monitoring.MonitoringState
import com.darkrockstudios.apps.hammer.monitoring.SecurityRepository
import com.darkrockstudios.apps.hammer.account.mfa.MfaRepository
import com.darkrockstudios.apps.hammer.monitoring.StoryReaderCollector
import com.darkrockstudios.apps.hammer.monitoring.StoryReaderRepository
import com.darkrockstudios.apps.hammer.monitoring.UserActivityCollector
import com.darkrockstudios.apps.hammer.monitoring.UserActivityRepository
import com.darkrockstudios.apps.hammer.monitoring.isClientAbort
import com.darkrockstudios.apps.hammer.monitoring.recordMonitoredError
import com.darkrockstudios.apps.hammer.monitoring.toMonitoredStatus
import com.darkrockstudios.apps.hammer.plugin.NoticeSlot
import com.darkrockstudios.apps.hammer.plugin.pluginAdminNav
import com.darkrockstudios.apps.hammer.plugin.putAllowedUsersNotice
import com.darkrockstudios.apps.hammer.plugins.configureTemplating
import com.darkrockstudios.apps.hammer.project.ProjectAccessResolver
import com.darkrockstudios.apps.hammer.project.ProjectMemberRepository
import com.darkrockstudios.apps.hammer.project.ProjectSyncKey
import com.darkrockstudios.apps.hammer.project.ProjectSynchronizationSession
import com.darkrockstudios.apps.hammer.project.access.ProjectAccessRepository
import com.darkrockstudios.apps.hammer.projects.ProjectsRepository
import com.darkrockstudios.apps.hammer.projects.ProjectsSynchronizationSession
import com.darkrockstudios.apps.hammer.secret.KeyringManager
import com.darkrockstudios.apps.hammer.story.StoryImageService
import com.darkrockstudios.apps.hammer.story.StoryImageSigner
import com.darkrockstudios.apps.hammer.story.StoryRendererService
import com.darkrockstudios.apps.hammer.syncsessionmanager.SyncSessionManager
import com.darkrockstudios.apps.hammer.utilities.MarkdownRenderer
import com.darkrockstudios.apps.hammer.utilities.ServerSecretManager
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.session
import io.ktor.server.http.content.ETagProvider
import io.ktor.server.http.content.staticResources
import io.ktor.server.mustache.MustacheContent
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.ApplicationRequest
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import kotlinx.coroutines.runBlocking
import org.koin.core.qualifier.named
import org.koin.ktor.ext.get
import org.koin.ktor.ext.inject
import java.security.MessageDigest
import java.util.Locale
import kotlin.time.Duration.Companion.days

fun Route.frontend() {
	val accountsRepository: AccountsRepository by inject()
	val accountsComponent: com.darkrockstudios.apps.hammer.account.AccountsComponent by inject()
	val termsOfServiceRepository: com.darkrockstudios.apps.hammer.account.TermsOfServiceRepository by inject()
	val whiteListRepository: WhiteListRepository by inject()
	val configRepository: ConfigRepository by inject()
	val projectsRepository: ProjectsRepository by inject()
	val storyRendererService: StoryRendererService by inject()
	val projectAccessRepository: ProjectAccessRepository by inject()
	val penNameUseCase: PenNameUseCase by inject()
	val releasePenName: ReleasePenNameUseCase by inject()
	val bioService: BioService by inject()
	val storyMatureWarningRepository: StoryMatureWarningRepository by inject()
	val matureWarningGate: MatureWarningGate by inject()
	val portraitService: PortraitService by inject()
	val accountDeletionUseCase: AccountDeletionUseCase by inject()
	val serverConfig: ServerConfig by inject()
	val passwordResetRepository: PasswordResetRepository by inject()
	val requestPasswordReset: RequestPasswordResetUseCase by inject()
	val markdownRenderer: MarkdownRenderer by inject()
	val reviewRepository: com.darkrockstudios.apps.hammer.review.ReviewRepository by inject()
	val metricsRepository: MetricsRepository by inject()
	val errorRepository: ErrorRepository by inject()
	val securityRepository: SecurityRepository by inject()
	val mfaRepository: MfaRepository by inject()
	val userActivityRepository: UserActivityRepository by inject()
	val storyReaderRepository: StoryReaderRepository by inject()
	val reviewStatsRepository: com.darkrockstudios.apps.hammer.monitoring.ReviewStatsRepository by inject()
	// Resolved only when the feature is on, so route tests with narrow Koin modules need not define it.
	val languageToolStatsRepository: com.darkrockstudios.apps.hammer.monitoring.LanguageToolStatsRepository? =
		if (serverConfig.languageToolEnabled) inject<com.darkrockstudios.apps.hammer.monitoring.LanguageToolStatsRepository>().value else null
	val storyReaderCollector: StoryReaderCollector by inject()
	val storyKudosRepository: StoryKudosRepository by inject()
	val serverProjectDataRepository: com.darkrockstudios.apps.hammer.project.ServerProjectDataRepository by inject()
	val storyImageService: StoryImageService by inject()
	val projectAccessResolver: ProjectAccessResolver by inject()
	val projectMemberRepository: ProjectMemberRepository by inject()
	val storyImageSigner: StoryImageSigner by inject()
	val recurringTaskRegistry: com.darkrockstudios.apps.hammer.scheduling.RecurringTaskRegistry by inject()
	val healthService: com.darkrockstudios.apps.hammer.health.HealthService by inject()
	val clock: kotlin.time.Clock by inject()
	val blogFeedRepository: com.darkrockstudios.apps.hammer.services.blogfeed.BlogFeedRepository by inject()
	val projectsSyncManager: SyncSessionManager<Long, ProjectsSynchronizationSession> by inject(named(PROJECTS_SYNC_MANAGER))
	val projectSyncManager: SyncSessionManager<ProjectSyncKey, ProjectSynchronizationSession> by inject(named(PROJECT_SYNC_MANAGER))


	// Only inject EmailService if email is enabled at server level
	val emailService: EmailService? = if (serverConfig.emailProviderType != null) {
		inject<EmailService>().value
	} else {
		null
	}

	staticResources("/assets", "/assets") {
		etag(ETagProvider.StrongSha256)
	}

	robotsRoutes()
	sitemapRoutes(serverConfig, accountsRepository, projectAccessRepository, configRepository)
	setupPage(serverConfig)
	homePage(
		serverConfig,
		configRepository,
		markdownRenderer,
		blogFeedRepository,
		accountsRepository,
		projectAccessRepository,
		storyMatureWarningRepository,
		portraitService,
	)
	aboutPage(configRepository, serverConfig, accountsRepository, projectAccessRepository, markdownRenderer)
	termsOfServicePage()
	privacyPolicyPage()
	localeRoutes()
	authRoutes(accountsRepository, whiteListRepository, configRepository, securityRepository, mfaRepository, clock)
	signupPage(
		accountsComponent,
		accountsRepository,
		whiteListRepository,
		termsOfServiceRepository,
		configRepository,
		securityRepository,
	)
	passwordResetRoutes(passwordResetRepository, requestPasswordReset)
	securityPage(accountsRepository, mfaRepository, clock)
	dashboardPage(
		projectsRepository,
		accountsRepository,
		penNameUseCase,
		releasePenName,
		bioService,
		accountDeletionUseCase,
		serverConfig,
		markdownRenderer,
		projectMemberRepository,
		projectAccessResolver,
		whiteListRepository,
		portraitService,
	)
	storyPage(
		storyRendererService,
		projectAccessRepository,
		projectsRepository,
		accountsRepository,
		reviewRepository,
		storyReaderRepository, storyKudosRepository, serverProjectDataRepository, storyImageService,
		projectMemberRepository, projectAccessResolver, clock,
		storyMatureWarningRepository,
	)
	coAuthorRoutes(projectsRepository, projectAccessResolver, projectMemberRepository, accountsRepository)
	storyReadPage(
		storyRendererService,
		projectsRepository,
		projectAccessResolver,
		serverProjectDataRepository,
		storyImageService,
	)
	reviewFrontend(
		reviewRepository = reviewRepository,
		projectsRepository = projectsRepository,
		storyRendererService = storyRendererService,
		accountsRepository = accountsRepository,
		markdownRenderer = markdownRenderer,
		reviewInviteMailer = emailService?.let { com.darkrockstudios.apps.hammer.review.ReviewInviteMailer(it) },
		reviewSubmittedMailer = emailService?.let { com.darkrockstudios.apps.hammer.review.ReviewSubmittedMailer(it) },
		clock = clock,
	)
	authorPage(accountsRepository, projectAccessRepository, markdownRenderer, serverConfig, storyMatureWarningRepository, portraitService)
	publicStoryPage(
		storyRendererService,
		projectAccessRepository,
		storyReaderCollector,
		accountsRepository,
		projectsRepository,
		serverProjectDataRepository,
		storyImageService,
		storyImageSigner,
		serverConfig,
		matureWarningGate,
		clock,
	)
	storyKudosRoutes(
		accountsRepository,
		projectsRepository,
		projectAccessRepository,
		storyKudosRepository,
		matureWarningGate,
	)
	if (serverConfig.richLinkPreviews) {
		val ogImageService by inject<OgImageService>()
		ogImageRoutes(accountsRepository, projectAccessRepository, ogImageService)
	}
	adminPage(
		whiteListRepository,
		configRepository,
		accountsRepository,
		projectsRepository,
		accountDeletionUseCase,
		mfaRepository,
		serverConfig,
		emailService,
		metricsRepository,
		errorRepository,
		securityRepository,
		userActivityRepository,
		storyReaderRepository,
		reviewStatsRepository,
		recurringTaskRegistry,
		healthService,
		projectsSyncManager,
		projectSyncManager,
		clock,
		languageToolStatsRepository,
	)
	communityPage(projectAccessRepository, accountsRepository, portraitService, serverConfig, storyMatureWarningRepository)
}

const val COOKIE_USER_SESSION = "user_session"
const val COOKIE_PENDING_MFA_SESSION = "mfa_pending"
const val COOKIE_SHARE_ACCESS_SESSION = "share_access"
const val COOKIE_MATURE_ACCEPTED_SESSION = "mature_accepted"

/**
 * Encrypts and authenticates the web session cookie so a client cannot forge or
 * tamper with [UserSession]. Encrypt-then-MAC: a modified or fabricated cookie
 * fails the MAC and is dropped, leaving the request unauthenticated.
 *
 * Two distinct AES and HMAC keys are derived from the same secret via SHA-256
 * with domain separation. Rotating the underlying secret invalidates all existing
 * web sessions, forcing a re-login.
 */
internal fun userSessionTransformer(keyMaterial: ByteArray): SessionTransportTransformerEncrypt =
	sessionTransformer(keyMaterial, "hammer.web.session")

/** Keyed apart from [userSessionTransformer] so neither cookie's value is accepted as the other. */
internal fun pendingMfaSessionTransformer(keyMaterial: ByteArray): SessionTransportTransformerEncrypt =
	sessionTransformer(keyMaterial, "hammer.web.mfa-pending")

/** Keyed apart from the sign-in cookies, so none of them is accepted as another. */
internal fun shareAccessSessionTransformer(keyMaterial: ByteArray): SessionTransportTransformerEncrypt =
	sessionTransformer(keyMaterial, "hammer.web.share-access")

internal fun matureAcceptedSessionTransformer(keyMaterial: ByteArray): SessionTransportTransformerEncrypt =
	sessionTransformer(keyMaterial, "hammer.web.mature-accepted")

private fun sessionTransformer(keyMaterial: ByteArray, label: String): SessionTransportTransformerEncrypt {
	// AES-128: the transformer generates an IV sized to the encryption key, and
	// AES/CBC requires a 16-byte IV. The sign key has no length constraint.
	val encryptionKey = deriveKey(keyMaterial, "$label.encrypt").copyOf(16)
	val signKey = deriveKey(keyMaterial, "$label.sign")
	return SessionTransportTransformerEncrypt(encryptionKey, signKey)
}

private fun deriveKey(keyMaterial: ByteArray, label: String): ByteArray {
	val digest = MessageDigest.getInstance("SHA-256")
	digest.update(keyMaterial)
	digest.update(label.toByteArray(Charsets.UTF_8))
	return digest.digest()
}

fun Application.configureFrontEnd() {
	configureTemplating()

	val errorRepository: ErrorRepository by inject()
	val monitoringState: MonitoringState by inject()
	val keyringManager: KeyringManager by inject()
	val serverSecretManager: ServerSecretManager by inject()

	val sessionKeyMaterial = runBlocking {
		keyringManager.tokenHmacKeyOrNull() ?: serverSecretManager.getServerSecret()
	}.toByteArray(Charsets.UTF_8)

	install(plugin = Sessions) {
		cookie<UserSession>(COOKIE_USER_SESSION) {
			cookie.path = "/"
			cookie.maxAgeInSeconds = 7.days.inWholeSeconds
			cookie.extensions["SameSite"] = "lax"
			transform(userSessionTransformer(sessionKeyMaterial))
		}
		cookie<PendingMfaSession>(COOKIE_PENDING_MFA_SESSION) {
			cookie.path = "/login"
			cookie.maxAgeInSeconds = PENDING_MFA_LIFETIME.inWholeSeconds
			cookie.extensions["SameSite"] = "lax"
			transform(pendingMfaSessionTransformer(sessionKeyMaterial))
		}
		// Site-wide, not scoped to one story's path: a path holding a non-ASCII pen name would
		// have to match the browser's encoding of it exactly. Each entry names its own share.
		cookie<ShareAccessSession>(COOKIE_SHARE_ACCESS_SESSION) {
			cookie.path = "/"
			cookie.maxAgeInSeconds = SHARE_ACCESS_LIFETIME.inWholeSeconds
			cookie.extensions["SameSite"] = "lax"
			transform(shareAccessSessionTransformer(sessionKeyMaterial))
		}
		// Every public story route is under /a/. Each entry carries its own expiry.
		cookie<MatureAcceptedSession>(COOKIE_MATURE_ACCEPTED_SESSION) {
			cookie.path = "/a/"
			cookie.maxAgeInSeconds = MATURE_ACCEPTED_LIFETIME.inWholeSeconds
			cookie.extensions["SameSite"] = "lax"
			transform(matureAcceptedSessionTransformer(sessionKeyMaterial))
		}
	}

	configureStatusPages(errorRepository, monitoringState)
}

/** Only the error and setup templates use error.css, so it is not part of the shared header. */
internal val ERROR_PAGE_STYLE = mapOf("page_stylesheet" to "/assets/css/error.css")

fun Application.configureStatusPages(
	errorRepository: ErrorRepository,
	monitoringState: MonitoringState,
) {
	fun ApplicationRequest.isApiCall(): Boolean = path().startsWith("/$API_ROUTE_PREFIX/")

	install(StatusPages) {
		status(HttpStatusCode.NotFound) { call, status ->
			if (call.request.isApiCall()) {
				call.respond(HttpStatusCode.NotFound)
			} else {
				call.respond(HttpStatusCode.NotFound, MustacheContent("notfound.mustache", call.withDefaults(ERROR_PAGE_STYLE)))
			}
		}
		status(HttpStatusCode.Unauthorized) { call, status ->
			// API routes answer 401 with their own HttpResponseError body; responding again
			// here would replace it with an empty one, leaving the client no way to tell a
			// wrong password from an unknown account or an expired token.
			if (!call.request.isApiCall()) {
				call.respond(
					HttpStatusCode.Unauthorized,
					MustacheContent("unauthorized.mustache", call.withDefaults(ERROR_PAGE_STYLE))
				)
			}
		}
		exception<Throwable> { call, cause ->
			// A client abort is not a server fault: skip the error log and
			// monitoring, and don't try to respond down a dead stream.
			if (cause.isClientAbort()) {
				call.application.log.debug(
					"Client aborted response for ${call.request.httpMethod.value} ${call.request.path()}"
				)
				return@exception
			}
			call.application.log.error(
				"Unhandled exception on ${call.request.httpMethod.value} ${call.request.path()}",
				cause
			)
			if (call.request.isApiCall()) {
				val status = HttpStatusCode.fromValue(cause.toMonitoredStatus())
				recordMonitoredError(call, cause, status.value, errorRepository, monitoringState)
				call.respond(status)
			} else {
				recordMonitoredError(
					call,
					cause,
					HttpStatusCode.InternalServerError.value,
					errorRepository,
					monitoringState
				)
				call.respond(
					HttpStatusCode.InternalServerError,
					MustacheContent("servererror.mustache", call.withDefaults(ERROR_PAGE_STYLE))
				)
			}
		}
	}
}

const val SESSION_AUTH = "auth-session"

fun AuthenticationConfig.frontendAuthentication(accountRepo: AccountsRepository, whitelistRepo: WhiteListRepository) {
	session<UserSession>(SESSION_AUTH) {
		validate { session ->
			if (sessionIsAuthorized(session, accountRepo, whitelistRepo)) session else null
		}
		challenge {
			call.respondRedirect("/login")
		}
	}
}

/**
 * Whether [session] should reach protected pages: the account must exist, not be
 * pending deletion, and either be an admin or be on the allowed users list.
 * Admin status is read from the account row, not the cookie, so a revoked
 * admin can't ride a stale session past the gate; the deletion check precedes the
 * admin allowance for the same reason. Must match the redirect gate in the login
 * page: if the two disagree, a logged-in but unauthorized user loops between
 * /login and /dashboard.
 */
suspend fun sessionIsAuthorized(
	session: UserSession,
	accountRepo: AccountsRepository,
	whitelistRepo: WhiteListRepository,
): Boolean {
	val account = runCatching { accountRepo.getAccount(session.userId) }.getOrNull()
	return account?.isActive(whitelistRepo) == true
}

private fun ExtraLink.toModel(locale: Locale): Map<String, Any> = mapOf(
	"url" to url,
	"icon" to icon,
	"title" to title(locale),
	"external" to isExternal,
)

fun MutableMap<String, Any>.addDefaults(): MutableMap<String, Any> {
	this["version"] = BuildMetadata.APP_VERSION
	return this
}

suspend fun ApplicationCall.withDefaults(data: Map<String, Any> = emptyMap()): MutableMap<String, Any> {
	val model = withMessages(data).addDefaults()
	model.putIfAbsent("title", msg("page_title"))
	// Self-referential canonical from the request path (query stripped). Pages whose query
	// params are content-bearing (e.g. story pagination) override this with their own value.
	model.putIfAbsent("canonicalUrl", canonicalUrl())
	// OpenGraph / Twitter card defaults; pages override ogType (profile/article) and may
	// override ogImage. Title, description, and url reuse the fields set above.
	model.putIfAbsent("ogType", "website")
	model.putIfAbsent("ogImage", canonicalUrl("/assets/images/og-default.png"))
	val session = sessions.get<UserSession>()
	if (session != null) {
		model["isLoggedIn"] = true
		model["sessionUsername"] = session.username
		get<UserActivityCollector>().record(session.userId, ActivityType.WEB)
	} else {
		model["isLoggedIn"] = false
	}

	val serverConfig = get<ServerConfig>()

	// Only admin templates render the admin-nav partial that consumes these.
	if (request.path().startsWith("/admin")) {
		// Not putIfAbsent: the argument would compute the nav even when the key is present.
		if ("pluginNavEntries" !in model) model["pluginNavEntries"] = pluginAdminNav()
		model.putIfAbsent("emailFeatureEnabled", serverConfig.emailProviderType != null)
		model.putIfAbsent("languageToolFeatureEnabled", serverConfig.languageToolEnabled)
	}

	val configRepository = get<ConfigRepository>()
	val aboutContent = configRepository.get(AdminServerConfig.ABOUT_SERVER)
	val hasAboutPage = aboutContent.isNotBlank()
	// Footer visibility keys off config, never a file read, so page renders stay off the filesystem.
	val hasTermsPage = serverConfig.termsOfService != null
	val hasPrivacyPage = serverConfig.privacyPolicy != null
	model["hasAboutPage"] = hasAboutPage
	model["hasTermsPage"] = hasTermsPage
	model["hasPrivacyPage"] = hasPrivacyPage

	// withMessages() already resolved the viewer's locale; re-resolving repeats its config
	// lookup, which is an uncached query for a request with no cookie or Accept-Language.
	val locale = (model["locale"] as? String)?.let(Locale::forLanguageTag) ?: Locale.ENGLISH
	val footerExtraLinks = serverConfig.extraLinks.filter { it.placement.inFooter }.map { it.toModel(locale) }
	model["headerExtraLinks"] = serverConfig.extraLinks.filter { it.placement.inHeader }.map { it.toModel(locale) }
	model["footerExtraLinks"] = footerExtraLinks
	model["pluginsUrl"] = HammerLinks.PLUGINS
	model["developersUrl"] = HammerLinks.DEVELOPERS

	putAllowedUsersNotice(model, NoticeSlot.FOOTER, htmlKey = "footerNoticeHtml", providedKey = "footerNoticeProvided")

	// Add community enabled flag for header nav
	if (serverConfig.communityEnabled) {
		model["communityEnabled"] = true

		// This runs for every page on the server, so a database problem must cost the
		// nav badge and nothing else. The counts are decorative; the page is not.
		val stats = runCatching { get<CommunityStatsProvider>().get() }
			.onFailure { application.log.warn("Community stats unavailable for nav badge", it) }
			.getOrNull()

		// The badge stays off an empty server rather than advertising a zero.
		if (stats != null && stats.authors > 0) {
			val badgeMessages = model["msg"] as? MutableMap<String, Any>
			model["communityAuthorCount"] = stats.authors
			model["communityStoryCount"] = stats.stories
			badgeMessages?.put("community_badge_authors", localizedMsg(locale, "community_badge_authors", stats.authors))
			badgeMessages?.put("community_badge_stories", localizedMsg(locale, "community_badge_stories", stats.stories))
			badgeMessages?.put("community_badge_label", localizedMsg(locale, "community_badge_label", stats.authors))
		}
	}

	// Add development mode flag for header banner
	if (application.developmentMode) {
		model["isDev"] = true
	}

	// Inject web analytics on public (logged-out) pages only
	if (session == null) {
		serverConfig.analytics.provider?.let { provider ->
			model["analyticsEnabled"] = true
			model["analyticsHead"] = provider.headSnippet()
			model["analyticsBridge"] = provider.eventBridge()
		}
	}

	return model
}