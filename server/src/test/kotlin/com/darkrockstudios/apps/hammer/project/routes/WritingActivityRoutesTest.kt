package com.darkrockstudios.apps.hammer.project.routes

import com.darkrockstudios.apps.hammer.account.ReleasePenNameUseCase
import com.darkrockstudios.apps.hammer.account.RequestPasswordResetUseCase
import com.darkrockstudios.apps.hammer.account.AccountsComponent
import com.darkrockstudios.apps.hammer.account.AccountsRepository
import com.darkrockstudios.apps.hammer.account.BioService
import com.darkrockstudios.apps.hammer.account.PortraitService
import com.darkrockstudios.apps.hammer.account.PasswordResetRepository
import com.darkrockstudios.apps.hammer.account.PenNameUseCase
import com.darkrockstudios.apps.hammer.admin.AdminComponent
import com.darkrockstudios.apps.hammer.admin.ConfigRepository
import com.darkrockstudios.apps.hammer.admin.WhiteListRepository
import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.base.http.writingactivity.DeviceLog
import com.darkrockstudios.apps.hammer.base.http.writingactivity.WritingActivityResponse
import com.darkrockstudios.apps.hammer.base.http.writingactivity.WritingActivitySlot
import com.darkrockstudios.apps.hammer.base.http.writingactivity.WritingSession
import com.darkrockstudios.apps.hammer.plugins.configureLocalization
import com.darkrockstudios.apps.hammer.plugins.configureRouting
import com.darkrockstudios.apps.hammer.plugins.configureSecurity
import com.darkrockstudios.apps.hammer.plugins.configureSerialization
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.project.ProjectAccess
import com.darkrockstudios.apps.hammer.project.ProjectAccessResolver
import com.darkrockstudios.apps.hammer.project.ProjectAccessResult
import com.darkrockstudios.apps.hammer.project.ProjectDefinition
import com.darkrockstudios.apps.hammer.project.ProjectEntityDatasource
import com.darkrockstudios.apps.hammer.project.ProjectEntityRepository
import com.darkrockstudios.apps.hammer.project.ProjectNotFound
import com.darkrockstudios.apps.hammer.project.ServerProjectDataRepository
import com.darkrockstudios.apps.hammer.project.ServerWritingActivityRepository
import com.darkrockstudios.apps.hammer.project.access.ProjectAccessRepository
import com.darkrockstudios.apps.hammer.projects.ProjectsRepository
import com.darkrockstudios.apps.hammer.story.StoryRendererService
import com.darkrockstudios.apps.hammer.utilities.MarkdownRenderer
import com.darkrockstudios.apps.hammer.utilities.SResult
import com.darkrockstudios.apps.hammer.utils.BaseTest
import com.darkrockstudios.apps.hammer.utils.setupKtorTestKoin
import com.darkrockstudios.apps.hammer.utils.testAccount
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import io.mockk.MockKAnnotations
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.impl.annotations.MockK
import io.mockk.mockk
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class WritingActivityRoutesTest : BaseTest() {

	@MockK(relaxed = true)
	private lateinit var accountsRepository: AccountsRepository

	@MockK(relaxed = true)
	private lateinit var whiteListRepository: WhiteListRepository

	@MockK(relaxed = true)
	private lateinit var serverWritingActivityRepository: ServerWritingActivityRepository

	@MockK(relaxed = true)
	private lateinit var serverProjectDataRepository: ServerProjectDataRepository

	@MockK(relaxed = true)
	private lateinit var projectEntityRepository: ProjectEntityRepository

	@MockK(relaxed = true)
	private lateinit var projectEntityDatasource: ProjectEntityDatasource

	@MockK(relaxed = true)
	private lateinit var projectAccessResolver: ProjectAccessResolver

	@MockK(relaxed = true)
	private lateinit var projectAccessRepository: ProjectAccessRepository

	@MockK(relaxed = true)
	private lateinit var projectsRepository: ProjectsRepository

	@MockK(relaxed = true)
	private lateinit var accountsComponent: AccountsComponent

	@MockK(relaxed = true)
	private lateinit var adminComponent: AdminComponent

	@MockK(relaxed = true)
	private lateinit var configRepository: ConfigRepository

	@MockK(relaxed = true)
	private lateinit var storyRendererService: StoryRendererService

	@MockK(relaxed = true)
	private lateinit var penNameUseCase: PenNameUseCase

	@MockK(relaxed = true)
	private lateinit var bioService: BioService

	@MockK(relaxed = true)
	private lateinit var passwordResetRepository: PasswordResetRepository

	@MockK(relaxed = true)
	private lateinit var markdownRenderer: MarkdownRenderer

	private val json: Json = Json { ignoreUnknownKeys = true }

	private lateinit var testModule: org.koin.core.module.Module

	private val bearerToken = "token-test"
	private val userId = 0L
	private val projectName = "TestProject"
	private val projectId = ProjectId("uuid-1")
	private val deviceId = "device-abc"

	@BeforeEach
	override fun setup() {
		super.setup()
		MockKAnnotations.init(this, relaxUnitFun = true)

		// The bearer gate loads the account after token validation; default to an active one.
		coEvery { accountsRepository.getAccountOrNull(any()) } returns testAccount()

		coEvery { projectAccessResolver.resolve(userId, projectId) } returns ProjectAccessResult.Granted(
			ProjectAccess(ProjectDefinition(projectName, projectId), OwnerId.unchecked(userId), isOwner = true)
		)

		testModule = module {
			single { accountsRepository }
			single { whiteListRepository }
			single { serverWritingActivityRepository }
			single { serverProjectDataRepository }
			single { projectEntityRepository }
			single<ProjectEntityDatasource> { projectEntityDatasource }
			single { projectAccessResolver }
			single { projectAccessRepository }
			single { projectsRepository }
			single { accountsComponent }
			single { adminComponent }
			single { configRepository }
			single { storyRendererService }
			single { penNameUseCase }
			single { bioService }
			single { mockk<PortraitService>(relaxed = true) }
			single { passwordResetRepository }
			single { mockk<RequestPasswordResetUseCase>() }
			single { mockk<ReleasePenNameUseCase>() }
			single { mockk<com.darkrockstudios.apps.hammer.projects.ProbeProjectChangesUseCase>() }
			single { markdownRenderer }
			single { mockk<com.darkrockstudios.apps.hammer.review.ReviewRepository>(relaxed = true) }
			single { mockk<com.darkrockstudios.apps.hammer.storyideas.ServerIdeasRepository>(relaxed = true) }
			single { mockk<com.darkrockstudios.apps.hammer.database.ProjectDao>(relaxed = true) }
			single { mockk<com.darkrockstudios.apps.hammer.account.AccountDeletionUseCase>(relaxed = true) }
			single { mockk<com.darkrockstudios.apps.hammer.account.TermsOfServiceRepository>(relaxed = true) }
			single { json }
		}
	}

	@Test
	fun `GET writing_activity returns slots on success`() = testApplication {
		val expected = WritingActivityResponse(
			slots = listOf(
				WritingActivitySlot(deviceId, DeviceLog(
					deviceLabel = "Desktop",
					sessions = listOf(
						WritingSession(
							startedAt = Instant.parse("2026-04-28T09:00:00Z"),
							endedAt = Instant.parse("2026-04-28T10:00:00Z"),
							wordsWritten = 120,
						)
					),
					authorId = 7,
					authorName = "Co Pen",
				))
			)
		)
		coEvery { accountsRepository.checkToken(userId, bearerToken) } returns SResult.success(0L)
		coEvery { whiteListRepository.isOnWhiteList(any()) } returns true
		coEvery {
			serverWritingActivityRepository.loadAll(
				OwnerId.unchecked(userId),
				ProjectDefinition(projectName, projectId),
			)
		} returns SResult.success(expected)

		application {
			setupKtorTestKoin(this@WritingActivityRoutesTest, testModule)
			configureSerialization()
			configureLocalization()
			configureSecurity()
			configureRouting()
		}
		val testClient = createClient { install(ContentNegotiation) { json(json) } }

		val response = testClient.get("api/project/$userId/${projectId.id}/writing_activity") {
			header("Authorization", "Bearer $bearerToken")
		}

		assertTrue(response.status.isSuccess())
		assertEquals(expected, response.body<WritingActivityResponse>())
	}

	@Test
	fun `GET writing_activity returns 404 when project missing`() = testApplication {
		coEvery { accountsRepository.checkToken(userId, bearerToken) } returns SResult.success(0L)
		coEvery { whiteListRepository.isOnWhiteList(any()) } returns true
		coEvery {
			serverWritingActivityRepository.loadAll(any(), any())
		} returns SResult.failure(ProjectNotFound(projectId))

		application {
			setupKtorTestKoin(this@WritingActivityRoutesTest, testModule)
			configureSerialization()
			configureLocalization()
			configureSecurity()
			configureRouting()
		}

		val response = client.get("api/project/$userId/${projectId.id}/writing_activity") {
			header("Authorization", "Bearer $bearerToken")
		}

		assertEquals(HttpStatusCode.NotFound, response.status)
	}

	@Test
	fun `POST writing_activity stores own slot stamped with the caller`() = testApplication {
		val log = DeviceLog(
			deviceLabel = "Desktop",
			sessions = listOf(
				WritingSession(
					startedAt = Instant.parse("2026-04-28T09:00:00Z"),
					endedAt = Instant.parse("2026-04-28T10:00:00Z"),
					wordsWritten = 120,
				)
			),
			authorId = 99,
			authorName = "Forged",
		)
		coEvery { accountsRepository.checkToken(userId, bearerToken) } returns SResult.success(0L)
		coEvery { accountsRepository.getAccountOrNull(userId) } returns testAccount().copy(pen_name = "Desk Pen")
		coEvery { whiteListRepository.isOnWhiteList(any()) } returns true
		coEvery {
			serverWritingActivityRepository.saveDeviceLog(any(), any(), any(), any(), any(), any())
		} returns SResult.success(Unit)

		application {
			setupKtorTestKoin(this@WritingActivityRoutesTest, testModule)
			configureSerialization()
			configureLocalization()
			configureSecurity()
			configureRouting()
		}
		val testClient = createClient { install(ContentNegotiation) { json(json) } }

		val response = testClient.post("api/project/$userId/${projectId.id}/writing_activity/$deviceId") {
			header("Authorization", "Bearer $bearerToken")
			contentType(ContentType.Application.Json)
			setBody(log)
		}

		assertTrue(response.status.isSuccess())
		coVerify {
			serverWritingActivityRepository.saveDeviceLog(
				owner = OwnerId.unchecked(userId),
				projectDef = ProjectDefinition(projectName, projectId),
				authorId = userId,
				authorName = "Desk Pen",
				deviceId = deviceId,
				log = log,
			)
		}
	}

	@Test
	fun `POST writing_activity by a co-author stores under the owner with the co-author as author`() = testApplication {
		val ownerId = 5L
		coEvery { accountsRepository.checkToken(userId, bearerToken) } returns SResult.success(0L)
		coEvery { accountsRepository.getAccountOrNull(userId) } returns testAccount().copy(pen_name = "Co Pen")
		coEvery { whiteListRepository.isOnWhiteList(any()) } returns true
		coEvery { projectAccessResolver.resolve(userId, projectId) } returns ProjectAccessResult.Granted(
			ProjectAccess(ProjectDefinition(projectName, projectId), OwnerId.unchecked(ownerId), isOwner = false)
		)
		coEvery {
			serverWritingActivityRepository.saveDeviceLog(any(), any(), any(), any(), any(), any())
		} returns SResult.success(Unit)

		application {
			setupKtorTestKoin(this@WritingActivityRoutesTest, testModule)
			configureSerialization()
			configureLocalization()
			configureSecurity()
			configureRouting()
		}
		val testClient = createClient { install(ContentNegotiation) { json(json) } }

		val response = testClient.post("api/project/$userId/${projectId.id}/writing_activity/$deviceId") {
			header("Authorization", "Bearer $bearerToken")
			contentType(ContentType.Application.Json)
			setBody(DeviceLog(deviceLabel = "Laptop"))
		}

		assertTrue(response.status.isSuccess())
		coVerify {
			serverWritingActivityRepository.saveDeviceLog(
				owner = OwnerId.unchecked(ownerId),
				projectDef = ProjectDefinition(projectName, projectId),
				authorId = userId,
				authorName = "Co Pen",
				deviceId = deviceId,
				log = DeviceLog(deviceLabel = "Laptop"),
			)
		}
	}

	@Test
	fun `GET writing_activity 410 Gone when project id unknown`() = testApplication {
		coEvery { accountsRepository.checkToken(userId, bearerToken) } returns SResult.success(0L)
		coEvery { whiteListRepository.isOnWhiteList(any()) } returns true
		coEvery { projectAccessResolver.resolve(userId, projectId) } returns ProjectAccessResult.Unknown

		application {
			setupKtorTestKoin(this@WritingActivityRoutesTest, testModule)
			configureSerialization()
			configureLocalization()
			configureSecurity()
			configureRouting()
		}
		val testClient = createClient { install(ContentNegotiation) { json(json) } }

		val response = testClient.get("api/project/$userId/${projectId.id}/writing_activity") {
			header("Authorization", "Bearer $bearerToken")
		}

		assertEquals(HttpStatusCode.Gone, response.status)
	}

	@Test
	fun `GET writing_activity 403 not_member when the project is someone else's`() = testApplication {
		coEvery { accountsRepository.checkToken(userId, bearerToken) } returns SResult.success(0L)
		coEvery { whiteListRepository.isOnWhiteList(any()) } returns true
		coEvery { projectAccessResolver.resolve(userId, projectId) } returns ProjectAccessResult.NotMember

		application {
			setupKtorTestKoin(this@WritingActivityRoutesTest, testModule)
			configureSerialization()
			configureLocalization()
			configureSecurity()
			configureRouting()
		}
		val testClient = createClient { install(ContentNegotiation) { json(json) } }

		val response = testClient.get("api/project/$userId/${projectId.id}/writing_activity") {
			header("Authorization", "Bearer $bearerToken")
		}

		assertEquals(HttpStatusCode.Forbidden, response.status)
		val error = response.body<HttpResponseError>()
		assertEquals(ApiErrorCode.NOT_MEMBER, error.error)
		assertEquals(ApiErrorCode.NOT_MEMBER, error.errorCode)
		coVerify(exactly = 0) { serverWritingActivityRepository.loadAll(any(), any()) }
	}
}
