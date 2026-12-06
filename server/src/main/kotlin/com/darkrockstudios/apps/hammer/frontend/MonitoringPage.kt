package com.darkrockstudios.apps.hammer.frontend

import com.darkrockstudios.apps.hammer.Error_log
import com.darkrockstudios.apps.hammer.admin.AdminServerConfig
import com.darkrockstudios.apps.hammer.admin.ConfigRepository
import com.darkrockstudios.apps.hammer.database.ReaderDay
import com.darkrockstudios.apps.hammer.frontend.utils.Toast
import com.darkrockstudios.apps.hammer.frontend.utils.formatInstant
import com.darkrockstudios.apps.hammer.frontend.utils.msg
import com.darkrockstudios.apps.hammer.frontend.utils.respondTemplateWithToast
import com.darkrockstudios.apps.hammer.health.HEALTH_ROUTE
import com.darkrockstudios.apps.hammer.health.HealthService
import com.darkrockstudios.apps.hammer.health.HealthService.Companion.health
import com.darkrockstudios.apps.hammer.health.JobState
import com.darkrockstudios.apps.hammer.monitoring.DailyActiveUsers
import com.darkrockstudios.apps.hammer.monitoring.EndpointStat
import com.darkrockstudios.apps.hammer.monitoring.ErrorRepository
import com.darkrockstudios.apps.hammer.monitoring.IgnoredErrorRule
import com.darkrockstudios.apps.hammer.monitoring.LATENCY_OVERFLOW_MS
import com.darkrockstudios.apps.hammer.monitoring.LanguageToolDay
import com.darkrockstudios.apps.hammer.monitoring.LanguageToolStats
import com.darkrockstudios.apps.hammer.monitoring.LanguageToolStatsRepository
import com.darkrockstudios.apps.hammer.monitoring.LogLine
import com.darkrockstudios.apps.hammer.monitoring.LogRingBuffer
import com.darkrockstudios.apps.hammer.monitoring.MetricsRepository
import com.darkrockstudios.apps.hammer.monitoring.ReviewDay
import com.darkrockstudios.apps.hammer.monitoring.ReviewStats
import com.darkrockstudios.apps.hammer.monitoring.ReviewStatsRepository
import com.darkrockstudios.apps.hammer.monitoring.SecurityAlert
import com.darkrockstudios.apps.hammer.monitoring.SecurityAlerts
import com.darkrockstudios.apps.hammer.monitoring.SecurityRepository
import com.darkrockstudios.apps.hammer.monitoring.StoryReaderRepository
import com.darkrockstudios.apps.hammer.monitoring.TimeSeriesPoint
import com.darkrockstudios.apps.hammer.monitoring.UserActivityRepository
import com.darkrockstudios.apps.hammer.monitoring.ignores
import com.darkrockstudios.apps.hammer.project.ProjectSynchronizationSession
import com.darkrockstudios.apps.hammer.projects.ProjectsSynchronizationSession
import com.darkrockstudios.apps.hammer.scheduling.RecurringTaskRegistry
import com.darkrockstudios.apps.hammer.scheduling.RecurringTaskStatus
import com.darkrockstudios.apps.hammer.syncsessionmanager.SyncSessionManager
import io.ktor.htmx.HxResponseHeaders
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.htmx.hx
import io.ktor.server.mustache.MustacheContent
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.ceil
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * The Monitoring section of the admin UI: an "analytics ledger" extension of the
 * Writer's Desk system. Overview is the glanceable dashboard; Performance is the
 * per-endpoint deep dive. Registered under the already-admin-gated /admin route.
 *
 * Dependencies are resolved from Koin lazily inside each request handler (rather
 * than injected when routes are built) so that route tests which boot the app
 * with a narrow mock module don't have to define monitoring beans they never use.
 */
fun Route.adminMonitoringPages(
	metricsRepository: MetricsRepository,
	configRepository: ConfigRepository,
	errorRepository: ErrorRepository,
	securityRepository: SecurityRepository,
	userActivityRepository: UserActivityRepository,
	storyReaderRepository: StoryReaderRepository,
	reviewStatsRepository: ReviewStatsRepository,
	recurringTaskRegistry: RecurringTaskRegistry,
	healthService: HealthService,
	projectsSyncManager: SyncSessionManager<Long, ProjectsSynchronizationSession>,
	projectSyncManager: SyncSessionManager<*, ProjectSynchronizationSession>,
	clock: Clock,
	languageToolStatsRepository: LanguageToolStatsRepository? = null,
) {
	route("/monitoring") {
		get {
			val enabled = configRepository.get(AdminServerConfig.MONITORING_CONFIG).enabled
			val since = clock.now() - 24.hours

			val totals = metricsRepository.getTotals(since)
			val stats = metricsRepository.getEndpointStats(since)
			val activeSyncs = projectsSyncManager.activeSessionCount() + projectSyncManager.activeSessionCount()

			val topSlow = stats.sortedByDescending { it.p95 }.take(5).map(::endpointRowModel)
			val securitySince = clock.now() - SecurityAlerts.WINDOW
			val securityAlerts = SecurityAlerts.derive(
				securityRepository.bruteForceEmails(securitySince),
				securityRepository.bruteForceIps(securitySince),
			).map(::securityAlertModel)
			// Critical security alerts lead; endpoint error-rate warnings follow.
			val alerts = securityAlerts + deriveAlerts(stats)
			val trafficSince = clock.now() - 30.days
			val chart = buildTrafficChart(metricsRepository.getTimeSeries(trafficSince, hourly = false))

			val now = clock.now()
			val activeUsers = userActivityRepository.activeUsersOverview(now)
			val hasActiveUsers = with(activeUsers) {
				listOf(sync.h24, sync.d7, sync.d30, web.h24, web.d7, web.d30).any { it > 0 }
			}

			val readers = storyReaderRepository.readerCounts(now)
			val hasReaders = listOf(readers.h24, readers.d7, readers.d30).any { it > 0 }
			val readersDaily = storyReaderRepository.dailyReaders(now)

			val reviews = reviewStatsRepository.overview(now)

			val model = mutableMapOf<String, Any>(
				"page_stylesheet" to "/assets/css/admin.css",
				"activeMonitoring" to true,
				"activeMonOverview" to true,
				"monitoringEnabled" to enabled,
				"statRequests" to formatCount(totals.requestCount),
				"statErrorRate" to formatPercent(totals.errorRate),
				"statP95" to formatLatency(totals.p95Ms),
				"statActiveSyncs" to activeSyncs,
				"hasAlerts" to alerts.isNotEmpty(),
				"alerts" to alerts,
				"topSlow" to topSlow,
				"hasTopSlow" to topSlow.isNotEmpty(),
				"chartJson" to chart,
				"hasActiveUsers" to hasActiveUsers,
				"usersSync24h" to formatCount(activeUsers.sync.h24),
				"usersSync7d" to formatCount(activeUsers.sync.d7),
				"usersSync30d" to formatCount(activeUsers.sync.d30),
				"usersWeb24h" to formatCount(activeUsers.web.h24),
				"usersWeb7d" to formatCount(activeUsers.web.d7),
				"usersWeb30d" to formatCount(activeUsers.web.d30),
				"activeUsersChartJson" to buildActiveUsersChart(activeUsers.daily),
				"hasReaders" to hasReaders,
				"readers24h" to formatCount(readers.h24),
				"readers7d" to formatCount(readers.d7),
				"readers30d" to formatCount(readers.d30),
				"readersChartJson" to buildReadersChart(readersDaily),
			)
			model.putAll(reviewStatsModel(reviews))
			if (languageToolStatsRepository != null) {
				model.putAll(languageToolStatsModel(languageToolStatsRepository.overview(now)))
			}

			call.respond(MustacheContent("admin-monitoring.mustache", call.withDefaults(model)))
		}

		get("/performance") {
			val range = call.request.queryParameters["range"] ?: RANGE_24H
			val since = clock.now() - rangeToDuration(range)
			val stats = metricsRepository.getEndpointStats(since)
			val hourly = range == RANGE_24H
			val labelFormat = if (hourly) "HH:00" else "MMM dd"
			val timeSeries = metricsRepository.getTimeSeries(since, hourly)
			val latencyChart = buildLatencyChart(timeSeries, labelFormat, chartLabelZone(hourly))

			val model = mutableMapOf<String, Any>(
				"page_stylesheet" to "/assets/css/admin.css",
				"activeMonitoring" to true,
				"activeMonPerformance" to true,
				"range24h" to (range == RANGE_24H),
				"range7d" to (range == RANGE_7D),
				"range30d" to (range == RANGE_30D),
				"endpoints" to stats.map(::endpointRowModel),
				"hasEndpoints" to stats.isNotEmpty(),
				"latencyChartJson" to latencyChart,
			)

			call.respond(MustacheContent("admin-monitoring-performance.mustache", call.withDefaults(model)))
		}

		get("/errors") {
			val range = call.request.queryParameters["range"] ?: RANGE_24H
			val since = clock.now() - rangeToDuration(range)
			val hourly = range == RANGE_24H
			val labelFormat = if (hourly) "HH:00" else "MMM dd"
			val timeSeries = metricsRepository.getTimeSeries(since, hourly)
			val errorRateChart = buildErrorRateChart(timeSeries, labelFormat, chartLabelZone(hourly))

			val routeFilter = call.request.queryParameters["route"]?.takeIf { it.isNotBlank() }
			val ignoreRules = configRepository.get(AdminServerConfig.IGNORED_ERROR_RULES)

			// Ignore rules are pattern-based, so the visible/ignored split happens
			// here rather than in SQL; rows are deduped groups, capped so a flood of
			// distinct fingerprints can't balloon the render.
			val allErrors = errorRepository.getRecent(0, ERROR_SCAN_CAP, routeFilter)
			val (ignoredErrors, activeErrors) = allErrors.partition { e ->
				ignoreRules.ignores(e.exception_type, e.route)
			}

			val pageSize = 20
			val totalPages = ceil(activeErrors.size.toDouble() / pageSize).toInt()
			val requestedPage = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
			val currentPage = if (totalPages > 0) requestedPage.coerceIn(0, totalPages - 1) else 0
			val errors = activeErrors
				.drop(currentPage * pageSize).take(pageSize)
				.map { errorRowModel(it, canIgnore = true) }

			val ignoredShown = ignoredErrors.take(IGNORED_DISPLAY_CAP)
				.map { errorRowModel(it, canIgnore = false) }
			val ruleModels = ignoreRules.map { rule ->
				mapOf(
					"type" to rule.exceptionType,
					"hasGlob" to (rule.routeGlob != null),
					"glob" to (rule.routeGlob ?: ""),
				)
			}

			val model = mutableMapOf<String, Any>(
				"page_stylesheet" to "/assets/css/admin.css",
				"activeMonitoring" to true,
				"activeMonErrors" to true,
				"range24h" to (range == RANGE_24H),
				"range7d" to (range == RANGE_7D),
				"range30d" to (range == RANGE_30D),
				"range" to range,
				"hasRouteFilter" to (routeFilter != null),
				"routeFilter" to (routeFilter ?: ""),
				"routeFilterEnc" to (routeFilter?.let { URLEncoder.encode(it, "UTF-8") } ?: ""),
				"errorRateChartJson" to errorRateChart,
				"errors" to errors,
				"hasErrors" to errors.isNotEmpty(),
				"currentPageDisplay" to currentPage + 1,
				"totalPages" to totalPages,
				"hasPrev" to (currentPage > 0),
				"hasNext" to (currentPage < totalPages - 1),
				"prevPage" to currentPage - 1,
				"nextPage" to currentPage + 1,
				"isPaged" to (totalPages > 1),
				"ignoredErrors" to ignoredShown,
				"hasIgnoredErrors" to ignoredShown.isNotEmpty(),
				"ignoredCount" to ignoredErrors.size,
				"ignoredTruncated" to (ignoredErrors.size > IGNORED_DISPLAY_CAP),
				"ignoreRules" to ruleModels,
				"hasIgnoreRules" to ruleModels.isNotEmpty(),
			)

			call.respond(MustacheContent("admin-monitoring-errors.mustache", call.withDefaults(model)))
		}

		// HTMX: add an ignore rule. Posted from a row's "ignore" buttons (type,
		// optionally narrowed to its route) or the free-form add-rule field.
		hx.post("/errors/ignore") {
			val params = call.receiveParameters()
			val type = params["type"]?.trim().orEmpty()
			val glob = params["routeGlob"]?.trim()?.takeIf { it.isNotBlank() }
			if (type.isNotEmpty()) {
				ignoreRulesMutex.withLock {
					val rules = configRepository.get(AdminServerConfig.IGNORED_ERROR_RULES)
					val rule = IgnoredErrorRule(type, glob)
					if (rule !in rules) {
						configRepository.set(AdminServerConfig.IGNORED_ERROR_RULES, rules + rule)
					}
				}
			}
			call.response.header(HxResponseHeaders.Refresh, "true")
			call.respond(HttpStatusCode.OK, "")
		}

		hx.post("/errors/unignore") {
			val params = call.receiveParameters()
			val type = params["type"]?.trim().orEmpty()
			val glob = params["routeGlob"]?.trim()?.takeIf { it.isNotBlank() }
			ignoreRulesMutex.withLock {
				val rules = configRepository.get(AdminServerConfig.IGNORED_ERROR_RULES)
				configRepository.set(
					AdminServerConfig.IGNORED_ERROR_RULES,
					rules - IgnoredErrorRule(type, glob)
				)
			}
			call.response.header(HxResponseHeaders.Refresh, "true")
			call.respond(HttpStatusCode.OK, "")
		}

		// Full dump of the grouped errors (respecting the route filter) as JSON —
		// a complete, machine-readable format self-hosters can hand to maintainers.
		get("/errors/export") {
			val routeFilter = call.request.queryParameters["route"]?.takeIf { it.isNotBlank() }
			val total = errorRepository.getCount(routeFilter).toInt()
			val export = errorRepository.getRecent(0, total, routeFilter).map { e ->
				ErrorExport(
					exceptionType = e.exception_type,
					route = e.route,
					userId = e.user_id,
					status = e.status,
					occurrences = e.occurrence_count,
					firstSeen = e.first_seen.toString(),
					lastSeen = e.last_seen.toString(),
					message = e.message,
					stackTrace = e.stack_trace,
				)
			}
			val json = errorExportJson.encodeToString(ListSerializer(ErrorExport.serializer()), export)
			call.response.headers.append("Content-Disposition", "attachment; filename=\"hammer-errors.json\"")
			call.respondText(json, io.ktor.http.ContentType.Application.Json)
		}

		get("/security") {
			val since = clock.now() - 24.hours
			val attempts = securityRepository.getRecentAttempts(0, 50).map { a ->
				mapOf(
					"email" to (a.email ?: "—"),
					"ip" to (a.ip_address ?: "—"),
					"success" to a.success,
					"time" to formatInstant(a.attempted_at, "MMM dd, HH:mm:ss"),
				)
			}
			val topFailures = securityRepository.getTopFailingEmails(since, 10).map { f ->
				mapOf("email" to (f.email ?: "—"), "failures" to f.failures)
			}

			val model = mutableMapOf<String, Any>(
				"page_stylesheet" to "/assets/css/admin.css",
				"activeMonitoring" to true,
				"activeMonSecurity" to true,
				"topFailures" to topFailures,
				"hasTopFailures" to topFailures.isNotEmpty(),
				"attempts" to attempts,
				"hasAttempts" to attempts.isNotEmpty(),
			)

			call.respond(MustacheContent("admin-monitoring-security.mustache", call.withDefaults(model)))
		}

		get("/jobs") {
			val now = clock.now()
			val jobs = HealthService.jobsBySlug(recurringTaskRegistry.statuses())
				.map { (slug, status) -> jobStatusModel(status, slug, now) }
			val model = mutableMapOf<String, Any>(
				"page_stylesheet" to "/assets/css/admin.css",
				"activeMonitoring" to true,
				"activeMonJobs" to true,
				"jobs" to jobs,
				"hasJobs" to jobs.isNotEmpty(),
				"anyFailing" to jobs.any { it["failing"] == true },
				"healthRoute" to HEALTH_ROUTE,
				"healthDatabasePath" to "$HEALTH_ROUTE/database",
				"healthJobsPath" to "$HEALTH_ROUTE/jobs/{slug}",
			)
			model.putAll(healthTokenModel(healthService.tokenCreatedAt(), freshToken = null))
			call.respond(MustacheContent("admin-monitoring-jobs.mustache", call.withDefaults(model)))
		}

		// The plaintext token exists only in this response; just its hash is stored.
		hx.post("/jobs/health-token") {
			call.response.header(HttpHeaders.CacheControl, "no-store")
			val token = healthService.generateToken()
			respondTemplateWithToast(
				templatePath = "partials/health-token.mustache",
				model = call.withDefaults(healthTokenModel(healthService.tokenCreatedAt(), token)),
				message = call.msg("admin_mon_health_token_generated"),
			)
		}

		hx.post("/jobs/health-token/revoke") {
			call.response.header(HttpHeaders.CacheControl, "no-store")
			healthService.revokeToken()
			respondTemplateWithToast(
				templatePath = "partials/health-token.mustache",
				model = call.withDefaults(healthTokenModel(createdAt = null, freshToken = null)),
				message = call.msg("admin_mon_health_token_revoked"),
				toast = Toast.Info,
			)
		}

		get("/logs") {
			val model = mutableMapOf<String, Any>(
				"page_stylesheet" to "/assets/css/admin.css",
				"activeMonitoring" to true,
				"activeMonLogs" to true,
			)
			call.respond(MustacheContent("admin-monitoring-logs.mustache", call.withDefaults(model)))
		}

		// HTMX-polled fragment: the live tail, filtered by level + search query.
		get("/logs/tail") {
			val level = call.request.queryParameters["level"]
			val query = call.request.queryParameters["q"]
			val lines = LogRingBuffer.recent(minLevel = level, query = query, limit = 250).map(::logLineModel)
			val model = call.withDefaults(
				mutableMapOf<String, Any>("lines" to lines, "hasLines" to lines.isNotEmpty()),
			)
			call.respond(MustacheContent("partials/log-lines.mustache", model))
		}

		get("/logs/export") {
			val level = call.request.queryParameters["level"]
			val query = call.request.queryParameters["q"]
			val lines = LogRingBuffer.recent(minLevel = level, query = query, limit = LogRingBuffer.CAPACITY)
			val text = buildString {
				lines.forEach { line ->
					val ts = formatInstant(Instant.fromEpochMilliseconds(line.timestampMillis), "yyyy-MM-dd HH:mm:ss.SSS")
					appendLine("[$ts] ${line.level.padEnd(5)} ${line.logger} - ${line.message}")
				}
			}
			call.response.headers.append("Content-Disposition", "attachment; filename=\"server-logs.txt\"")
			call.respondText(text, io.ktor.http.ContentType.Text.Plain)
		}
	}
}

private fun logLineModel(line: LogLine): Map<String, Any> = mapOf(
	"time" to formatInstant(Instant.fromEpochMilliseconds(line.timestampMillis), "HH:mm:ss.SSS"),
	"level" to line.level,
	"levelClass" to line.level.lowercase(),
	"logger" to line.logger,
	"message" to line.message,
)

private fun healthTokenModel(createdAt: Instant?, freshToken: String?): Map<String, Any> = mapOf(
	"hasToken" to (createdAt != null),
	"tokenCreated" to (createdAt?.let { formatInstant(it, "MMM dd yyyy, HH:mm") } ?: ""),
	"hasFreshToken" to (freshToken != null),
	"kumaHeader" to (freshToken?.let { """{"Authorization": "Bearer $it"}""" } ?: ""),
)

// Status comes from the health check itself, so the page and /api/health never disagree.
private fun jobStatusModel(s: RecurringTaskStatus, slug: String, now: Instant): Map<String, Any> {
	val state = s.health(now).status
	return mapOf(
		"name" to s.name,
		"healthPath" to "$HEALTH_ROUTE/jobs/$slug",
		"failing" to (state != JobState.OK),
		"stateOk" to (state == JobState.OK),
		"stateStopped" to (state == JobState.STOPPED),
		"stateFailed" to (state == JobState.FAILED),
		"stateOverdue" to (state == JobState.OVERDUE),
		"lastRun" to (s.lastRun?.let { formatInstant(it, "MMM dd, HH:mm:ss") } ?: "—"),
		// Next run is only meaningful while the loop is alive to honor it.
		"nextRun" to (s.nextRun?.takeIf { s.running }?.let { formatInstant(it, "MMM dd, HH:mm:ss") } ?: "—"),
		"hasError" to (s.lastError != null),
		"lastError" to (s.lastError ?: ""),
	)
}

private fun errorRowModel(e: Error_log, canIgnore: Boolean): Map<String, Any> {
	val severity = severityFor(e.status)
	return mapOf(
		"type" to e.exception_type,
		"route" to (e.route ?: "—"),
		"routeRaw" to (e.route ?: ""),
		"hasRoute" to (e.route != null),
		"user" to (e.user_id?.toString() ?: "all"),
		"hasUser" to (e.user_id != null),
		"count" to e.occurrence_count,
		"status" to e.status,
		"severity" to severity,
		"severityIcon" to if (severity == "warning") "fa-triangle-exclamation" else "fa-circle-exclamation",
		"lastSeen" to formatInstant(e.last_seen, "MMM dd, HH:mm"),
		"message" to (e.message ?: ""),
		"hasMessage" to (e.message != null),
		"stackTrace" to (e.stack_trace ?: ""),
		"hasStack" to (e.stack_trace != null),
		"canIgnore" to canIgnore,
	)
}

/** Server-fault 5xx errors are loud; client-fault 4xx errors are quieter warnings. */
private fun severityFor(status: Int): String = if (status in 400..499) "warning" else "error"

// --- model helpers ---

private fun endpointRowModel(s: EndpointStat): Map<String, Any> = mapOf(
	"route" to s.route,
	"method" to s.method,
	"requestCount" to formatCount(s.requestCount),
	"requestCountRaw" to s.requestCount,
	"errorCount" to s.errorCount,
	"errorRate" to formatPercent(if (s.requestCount > 0) s.errorCount.toDouble() / s.requestCount else 0.0),
	"errorRateRaw" to if (s.requestCount > 0) (s.errorCount.toDouble() / s.requestCount * 100000).toLong() else 0L,
	"hasErrors" to (s.errorCount > 0),
	"p50" to formatLatency(s.p50),
	"p50Raw" to if (s.p50 == LATENCY_OVERFLOW_MS) 9999L else s.p50,
	"p95" to formatLatency(s.p95),
	"p95Raw" to if (s.p95 == LATENCY_OVERFLOW_MS) 9999L else s.p95,
	"p99" to formatLatency(s.p99),
	"p99Raw" to if (s.p99 == LATENCY_OVERFLOW_MS) 9999L else s.p99,
	"avg" to formatLatency(s.avgMs),
)

internal fun deriveAlerts(stats: List<EndpointStat>): List<Map<String, Any>> =
	stats.filter { it.requestCount >= ALERT_MIN_REQUESTS && it.errorCount.toDouble() / it.requestCount > ALERT_ERROR_RATE }
		.sortedByDescending { it.errorCount.toDouble() / it.requestCount }
		.map { s ->
			val rate = formatPercent(s.errorCount.toDouble() / s.requestCount)
			mapOf(
				"severity" to "warning",
				"route" to s.route,
				"detail" to "$rate of ${s.requestCount} requests failed in the last 24h",
				"href" to "/admin/monitoring/errors?route=${URLEncoder.encode(s.route, "UTF-8")}",
			)
		}

/** Renders a [SecurityAlert] into the Overview alert model (critical; links to the Security panel). */
private fun securityAlertModel(alert: SecurityAlert): Map<String, Any> = mapOf(
	"severity" to "critical",
	"route" to alert.subject,
	"detail" to alert.detail,
	"href" to "/admin/monitoring/security",
)

/**
 * Hourly buckets are ordinary instants, so they read best in the server's own zone. Daily buckets
 * are floored to the UTC day, so labeling one anywhere else shifts every point onto a neighboring
 * date.
 */
internal fun chartLabelZone(hourly: Boolean): ZoneId = if (hourly) ZoneId.systemDefault() else ZoneOffset.UTC

private fun buildErrorRateChart(points: List<TimeSeriesPoint>, labelFormat: String, zone: ZoneId): String {
	val payload = ErrorRateChartPayload(
		labels = points.map { formatInstant(it.bucketStart, labelFormat, zone) },
		errorRates = points.map { pt ->
			if (pt.requests > 0) pt.errors.toDouble() / pt.requests * 100.0 else 0.0
		},
	)
	return Json.encodeToString(ErrorRateChartPayload.serializer(), payload)
}

private fun buildLatencyChart(points: List<TimeSeriesPoint>, labelFormat: String, zone: ZoneId): String {
	val payload = LatencyChartPayload(
		labels = points.map { formatInstant(it.bucketStart, labelFormat, zone) },
		p95Ms = points.map { it.p95Ms },
	)
	return Json.encodeToString(LatencyChartPayload.serializer(), payload)
}

internal fun buildActiveUsersChart(daily: List<DailyActiveUsers>): String {
	val payload = ActiveUsersChartPayload(
		labels = daily.map { formatInstant(it.day, "MMM dd", ZoneOffset.UTC) },
		sync = daily.map { it.sync },
		web = daily.map { it.web },
	)
	return Json.encodeToString(ActiveUsersChartPayload.serializer(), payload)
}

internal fun buildReadersChart(daily: List<ReaderDay>): String {
	val payload = ReadersChartPayload(
		labels = daily.map { formatInstant(it.day, "MMM dd", ZoneOffset.UTC) },
		readers = daily.map { it.count },
	)
	return Json.encodeToString(ReadersChartPayload.serializer(), payload)
}

internal fun buildTrafficChart(points: List<TimeSeriesPoint>): String {
	val payload = ChartPayload(
		labels = points.map { formatInstant(it.bucketStart, "MMM dd", ZoneOffset.UTC) },
		requests = points.map { it.requests },
		errors = points.map { it.errors },
	)
	return Json.encodeToString(ChartPayload.serializer(), payload)
}

internal fun reviewStatsModel(stats: ReviewStats): Map<String, Any> {
	val status = stats.status
	// Flat per-status keys: Mustache can't look up a message by a dynamic key.
	val segments = listOf(
		"Waiting" to status.waiting,
		"Editing" to status.editing,
		"Awaiting" to status.awaitingAuthor,
		"Resolved" to status.resolved,
		"Canceled" to status.canceled,
		"Expired" to status.expired,
	).flatMap { (key, count) ->
		listOf(
			"review${key}Count" to formatCount(count),
			"review${key}Shown" to (count > 0),
			// Feeds a CSS flex-grow, so it must not take the server locale's decimal comma.
			"review${key}Share" to "%.2f".format(Locale.ROOT, if (status.total > 0) count * 100.0 / status.total else 0.0),
		)
	}
	fun rateOfTotal(n: Long) = if (status.total > 0) formatPercent(n.toDouble() / status.total) else "—"

	return segments.toMap() + mapOf(
		"hasReviews" to (status.total > 0),
		"reviewsRequested24h" to formatCount(stats.requested.h24),
		"reviewsRequested7d" to formatCount(stats.requested.d7),
		"reviewsRequested30d" to formatCount(stats.requested.d30),
		"reviewsReturned24h" to formatCount(stats.returned.h24),
		"reviewsReturned7d" to formatCount(stats.returned.d7),
		"reviewsReturned30d" to formatCount(stats.returned.d30),
		"reviewsResolved24h" to formatCount(stats.resolved.h24),
		"reviewsResolved7d" to formatCount(stats.resolved.d7),
		"reviewsResolved30d" to formatCount(stats.resolved.d30),
		"reviewsTotal" to formatCount(status.total),
		"reviewsOpenedRate" to rateOfTotal(status.opened),
		"reviewsReturnedRate" to rateOfTotal(status.returned),
		"reviewsTurnaround" to (stats.medianTurnaround?.let(::formatTurnaround) ?: "—"),
		"reviewsChartJson" to buildReviewsChart(stats.daily),
	)
}

internal fun languageToolStatsModel(stats: LanguageToolStats): Map<String, Any> = mapOf(
	// The windows nest and errors are a subset of requests, so the 30d figures decide.
	"hasLanguageToolUsage" to (stats.requests.d30 > 0 || stats.users.d30 > 0),
	"ltRequests24h" to formatCount(stats.requests.h24),
	"ltRequests7d" to formatCount(stats.requests.d7),
	"ltRequests30d" to formatCount(stats.requests.d30),
	"ltUsers24h" to formatCount(stats.users.h24),
	"ltUsers7d" to formatCount(stats.users.d7),
	"ltUsers30d" to formatCount(stats.users.d30),
	"ltErrors30d" to formatCount(stats.errors.d30),
	"languageToolChartJson" to buildLanguageToolChart(stats.daily),
)

internal fun buildLanguageToolChart(daily: List<LanguageToolDay>): String {
	val payload = LanguageToolChartPayload(
		labels = daily.map { formatInstant(it.day, "MMM dd", ZoneOffset.UTC) },
		requests = daily.map { it.requests },
		users = daily.map { it.users },
	)
	return Json.encodeToString(LanguageToolChartPayload.serializer(), payload)
}

internal fun formatTurnaround(d: Duration): String = when {
	d < 1.hours -> "${d.inWholeMinutes}m"
	d < 2.days -> "${d.inWholeHours}h"
	else -> "%.1fd".format(d.inWholeMinutes / (24.0 * 60))
}

private fun buildReviewsChart(daily: List<ReviewDay>): String {
	val payload = ReviewsChartPayload(
		labels = daily.map { formatInstant(it.day, "MMM dd", ZoneOffset.UTC) },
		requested = daily.map { it.requested },
		returned = daily.map { it.returned },
		resolved = daily.map { it.resolved },
	)
	return Json.encodeToString(ReviewsChartPayload.serializer(), payload)
}

private fun rangeToDuration(range: String) = when (range) {
	RANGE_7D -> 7.days
	RANGE_30D -> 30.days
	else -> 1.days
}

private fun formatCount(n: Long): String = "%,d".format(n)

private fun formatPercent(rate: Double): String = "%.1f%%".format(rate * 100)

private fun formatLatency(ms: Long): String = when {
	ms == LATENCY_OVERFLOW_MS -> ">2.5s"
	ms >= 1000 -> "%.1fs".format(ms / 1000.0)
	else -> "${ms}ms"
}

@Serializable
private data class ChartPayload(
	val labels: List<String>,
	val requests: List<Long>,
	val errors: List<Long>,
)

@Serializable
private data class ActiveUsersChartPayload(
	val labels: List<String>,
	val sync: List<Long>,
	val web: List<Long>,
)

@Serializable
private data class ReadersChartPayload(
	val labels: List<String>,
	val readers: List<Long>,
)

@Serializable
private data class LanguageToolChartPayload(
	val labels: List<String>,
	val requests: List<Long>,
	val users: List<Long>,
)

@Serializable
private data class ReviewsChartPayload(
	val labels: List<String>,
	val requested: List<Long>,
	val returned: List<Long>,
	val resolved: List<Long>,
)

private val errorExportJson = Json { prettyPrint = true }

@Serializable
private data class ErrorExport(
	val exceptionType: String,
	val route: String?,
	val userId: Long?,
	val status: Int,
	val occurrences: Long,
	val firstSeen: String,
	val lastSeen: String,
	val message: String?,
	val stackTrace: String?,
)

@Serializable
private data class ErrorRateChartPayload(
	val labels: List<String>,
	val errorRates: List<Double>,
)

@Serializable
private data class LatencyChartPayload(
	val labels: List<String>,
	val p95Ms: List<Long>,
)

private const val RANGE_24H = "24h"
private const val RANGE_7D = "7d"
private const val RANGE_30D = "30d"

/** Most-recent ignored groups rendered in the collapsed drawer; the export has the full set. */
private const val IGNORED_DISPLAY_CAP = 50

/** Most-recent error groups scanned per render for the visible/ignored split. */
private const val ERROR_SCAN_CAP = 2000

/** Serializes read-modify-write of the ignore-rule list so concurrent posts can't drop rules. */
private val ignoreRulesMutex = Mutex()
internal const val ALERT_MIN_REQUESTS = 20
internal const val ALERT_ERROR_RATE = 0.25
