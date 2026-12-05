package com.darkrockstudios.apps.hammer.monitoring

import com.darkrockstudios.apps.hammer.database.AccountDao
import com.darkrockstudios.apps.hammer.database.ApiMetricDao
import com.darkrockstudios.apps.hammer.database.UserActivityDao
import com.darkrockstudios.apps.hammer.e2e.util.SharedPostgresTestDatabase
import com.darkrockstudios.apps.hammer.utils.BaseTest
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class LanguageToolStatsRepositoryTest : BaseTest() {

	private lateinit var db: SharedPostgresTestDatabase
	private lateinit var metrics: ApiMetricDao
	private lateinit var activity: UserActivityDao
	private lateinit var repository: LanguageToolStatsRepository

	private val now = Instant.parse("2026-01-15T12:00:00Z")

	@BeforeEach
	override fun setup() {
		super.setup()
		db = SharedPostgresTestDatabase()
		db.initialize()
		setupKoin()
		metrics = ApiMetricDao(db)
		activity = UserActivityDao(db)
		repository = LanguageToolStatsRepository(MetricsRepository(metrics), activity)
	}

	private suspend fun createAccount(email: String): Long =
		AccountDao(db).createAccount(email, "hash", "secret", isAdmin = false)

	private suspend fun bucket(
		start: String,
		route: String,
		requests: Long,
		errors: Long = 0,
		size: String = MetricsRepository.BUCKET_HOUR,
	) = metrics.upsertBucket(
		bucketStart = Instant.parse(start), bucketSize = size, route = route, method = "POST",
		requestCount = requests, errorCount = errors, totalDurationMs = 0,
		le50 = 0, le100 = 0, le250 = 0, le500 = 0, le1000 = 0, le2500 = 0, leInf = 0,
	)

	private suspend fun active(userId: Long, hour: String, type: ActivityType = ActivityType.LANGUAGETOOL) =
		activity.recordActivity(userId, type.dbValue, Instant.parse(hour))

	@Test
	fun `counts only the two languagetool routes`() = runTest {
		bucket("2026-01-14T10:00:00Z", CHECK, requests = 10, errors = 2)
		bucket("2026-01-14T10:00:00Z", LANGUAGES, requests = 5)
		bucket("2026-01-14T10:00:00Z", "/api/services/{userId}", requests = 99)
		bucket("2026-01-14T10:00:00Z", "/api/project/{userId}/{projectId}/languagetool", requests = 99)

		val stats = repository.overview(now)

		assertEquals(15L, stats.requests.d30)
		assertEquals(2L, stats.errors.d30)
	}

	@Test
	fun `same user in several hours of one day counts once for that day`() = runTest {
		val a = createAccount("a@x.com")
		val b = createAccount("b@x.com")
		active(a, "2026-01-14T08:00:00Z")
		active(a, "2026-01-14T09:00:00Z")
		active(a, "2026-01-14T10:00:00Z")
		active(b, "2026-01-14T10:00:00Z")

		val stats = repository.overview(now)

		assertEquals(2L, stats.daily.single { it.day == Instant.parse("2026-01-14T00:00:00Z") }.users)
		assertEquals(2L, stats.users.d30)
	}

	@Test
	fun `ignores other activity types`() = runTest {
		val a = createAccount("a@x.com")
		active(a, "2026-01-15T10:00:00Z", ActivityType.SYNC)
		active(a, "2026-01-15T10:00:00Z", ActivityType.WEB)

		val stats = repository.overview(now)

		assertEquals(WindowCounts(0, 0, 0), stats.users)
		assertEquals(0L, stats.daily.sumOf { it.users })
	}

	@Test
	fun `windows split requests by age`() = runTest {
		bucket("2026-01-15T10:00:00Z", CHECK, requests = 1)
		bucket("2026-01-12T10:00:00Z", CHECK, requests = 10)
		bucket("2025-12-26T00:00:00Z", CHECK, requests = 100, size = MetricsRepository.BUCKET_DAY)
		// A DAY bucket starting at midnight six days ago is inside the 7d window.
		bucket("2026-01-09T00:00:00Z", CHECK, requests = 1000, size = MetricsRepository.BUCKET_DAY)

		val stats = repository.overview(now)

		assertEquals(WindowCounts(h24 = 1, d7 = 1011, d30 = 1111), stats.requests)
	}

	@Test
	fun `windows split users by age`() = runTest {
		val a = createAccount("a@x.com")
		val b = createAccount("b@x.com")
		val c = createAccount("c@x.com")
		active(a, "2026-01-15T10:00:00Z")
		active(b, "2026-01-12T10:00:00Z")
		active(c, "2025-12-26T10:00:00Z")

		val stats = repository.overview(now)

		assertEquals(WindowCounts(h24 = 1, d7 = 2, d30 = 3), stats.users)
	}

	@Test
	fun `daily series is gapless zero filled and merges hour and day buckets`() = runTest {
		bucket("2026-01-10T03:00:00Z", CHECK, requests = 2)
		bucket("2026-01-10T00:00:00Z", CHECK, requests = 3, size = MetricsRepository.BUCKET_DAY)

		val stats = repository.overview(now)

		assertEquals(31, stats.daily.size)
		assertEquals(Instant.parse("2025-12-16T00:00:00Z"), stats.daily.first().day)
		assertEquals(Instant.parse("2026-01-15T00:00:00Z"), stats.daily.last().day)
		assertEquals(5L, stats.daily.single { it.day == Instant.parse("2026-01-10T00:00:00Z") }.requests)
		assertEquals(5L, stats.daily.sumOf { it.requests })
	}

	private companion object {
		const val CHECK = "/api/services/{userId}/languagetool/v2/check"
		const val LANGUAGES = "/api/services/{userId}/languagetool/v2/languages"
	}
}
