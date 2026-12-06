package com.darkrockstudios.apps.hammer.monitoring

import com.darkrockstudios.apps.hammer.Api_metric_bucket
import com.darkrockstudios.apps.hammer.User_activity
import com.darkrockstudios.apps.hammer.base.http.API_ROUTE_PREFIX
import com.darkrockstudios.apps.hammer.base.http.HammerService
import com.darkrockstudios.apps.hammer.base.http.SERVICES_ROUTE
import com.darkrockstudios.apps.hammer.database.ApiMetricDao
import com.darkrockstudios.apps.hammer.database.UserActivityDao
import com.darkrockstudios.apps.hammer.utilities.truncateToUtcDay
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * Admin usage stats for the LanguageTool proxy. Requests are read from the API metric
 * buckets (so they need API metrics tracking on) and active users from the
 * [ActivityType.LANGUAGETOOL] rows of the user activity table.
 */
class LanguageToolStatsRepository(
	private val apiMetricDao: ApiMetricDao,
	private val userActivityDao: UserActivityDao,
) {

	suspend fun overview(now: Instant): LanguageToolStats {
		val firstDay = (now - 30.days).truncateToUtcDay()
		val buckets = (apiMetricDao.getBucketsSince(BUCKET_HOUR, firstDay) + apiMetricDao.getBucketsSince(BUCKET_DAY, firstDay))
			.filter { isLanguageToolRoute(it.route) }
		val activity = userActivityDao.getActivitySince(firstDay)
			.filter { it.activity_type == ActivityType.LANGUAGETOOL.dbValue }

		val requestsByDay = buckets.groupBy { it.bucket_start.truncateToUtcDay() }
			.mapValues { (_, rows) -> rows.sumOf { it.request_count } }
		val usersByDay = activity.groupBy { it.hour_bucket.truncateToUtcDay() }
			.mapValues { (_, rows) -> rows.mapTo(HashSet()) { it.user_id }.size.toLong() }

		val daily = ArrayList<LanguageToolDay>()
		var day = firstDay
		val lastDay = now.truncateToUtcDay()
		while (day <= lastDay) {
			daily += LanguageToolDay(day, requestsByDay[day] ?: 0L, usersByDay[day] ?: 0L)
			day += 1.days
		}

		return LanguageToolStats(
			requests = bucketWindows(now, buckets) { it.request_count },
			errors = bucketWindows(now, buckets) { it.error_count },
			users = WindowCounts(
				h24 = distinctUsersSince(activity, now - 24.hours),
				d7 = distinctUsersSince(activity, now - 7.days),
				d30 = distinctUsersSince(activity, now - 30.days),
			),
			daily = daily,
		)
	}

	/** DAY buckets start at midnight, so the 7d and 30d cutoffs snap to the day or the boundary day would drop out. */
	private fun bucketWindows(now: Instant, rows: List<Api_metric_bucket>, value: (Api_metric_bucket) -> Long): WindowCounts {
		fun sumSince(cutoff: Instant) = rows.filter { it.bucket_start >= cutoff }.sumOf(value)
		return WindowCounts(
			h24 = sumSince(now - 24.hours),
			d7 = sumSince((now - 7.days).truncateToUtcDay()),
			d30 = sumSince((now - 30.days).truncateToUtcDay()),
		)
	}

	private fun distinctUsersSince(rows: List<User_activity>, cutoff: Instant): Long =
		rows.filter { it.hour_bucket >= cutoff }.mapTo(HashSet()) { it.user_id }.size.toLong()

	private fun isLanguageToolRoute(route: String): Boolean =
		route.startsWith("/$API_ROUTE_PREFIX/$SERVICES_ROUTE/") && route.contains("/${HammerService.LANGUAGETOOL}/")

	private companion object {
		// The bucket sizes the API metrics are stored under (api_metric_bucket.bucket_size).
		const val BUCKET_HOUR = "HOUR"
		const val BUCKET_DAY = "DAY"
	}
}

data class LanguageToolStats(
	val requests: WindowCounts,
	val errors: WindowCounts,
	val users: WindowCounts,
	val daily: List<LanguageToolDay>,
)

data class LanguageToolDay(
	val day: Instant,
	val requests: Long,
	val users: Long,
)
