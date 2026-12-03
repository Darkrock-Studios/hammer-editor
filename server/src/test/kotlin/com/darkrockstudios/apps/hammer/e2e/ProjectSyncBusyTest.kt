package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.BeginProjectsSyncResponse
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.HAMMER_PROTOCOL_HEADER
import com.darkrockstudios.apps.hammer.base.http.HAMMER_PROTOCOL_VERSION
import com.darkrockstudios.apps.hammer.base.http.HEADER_SYNC_ID
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.base.http.Token
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData.createAuthToken
import com.darkrockstudios.apps.hammer.e2e.util.TestDataSet1
import com.darkrockstudios.apps.hammer.utils.SERVER_EMPTY
import com.darkrockstudios.apps.hammer.utils.createTestServer
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.headers
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A project sync refused because something else holds the project says it's busy, with
 * Retry-After, so the client waits and tries again instead of failing the sync.
 */
class ProjectSyncBusyTest : ProjectSyncTestBase() {

	private val userId = 1L
	private val emptyState = ClientEntityState(entities = emptySet())

	private suspend fun setUp(vararg installs: String): List<Token> {
		val database = database()
		createTestServer(SERVER_EMPTY, fileSystem, database)
		TestDataSet1.createFullDataset(database, encryptor())
		val tokens = installs.map { createAuthToken(userId, it, database = database, tokenHasher = tokenHasher()) }
		doStartServer()
		return tokens
	}

	private suspend fun assertBusy(response: HttpResponse) {
		assertEquals(HttpStatusCode.Conflict, response.status)
		assertEquals(ApiErrorCode.PROJECT_SYNC_IN_PROGRESS, response.body<HttpResponseError>().errorCode)
		assertEquals("5", response.headers[HttpHeaders.RetryAfter])
	}

	private fun HttpRequestBuilder.authHeaders(token: Token) = headers {
		append(HAMMER_PROTOCOL_HEADER, HAMMER_PROTOCOL_VERSION.toString())
		append("Authorization", "Bearer ${token.auth}")
	}

	private suspend fun HttpClient.beginAccountSync(token: Token): String {
		val response = post(api("projects/$userId/begin_sync")) { authHeaders(token) }
		assertEquals(HttpStatusCode.OK, response.status)
		return response.body<BeginProjectsSyncResponse>().syncId
	}

	private suspend fun HttpClient.accountRequest(
		path: String,
		token: Token,
		syncId: String,
		vararg params: Pair<String, String>,
	): HttpResponse = post(api("projects/$userId/$path")) {
		authHeaders(token)
		headers { append(HEADER_SYNC_ID, syncId) }
		parameter("projectId", TestDataSet1.project1.uuid)
		params.forEach { (key, value) -> parameter(key, value) }
	}

	private suspend fun HttpClient.deleteProjectRequest(token: Token, syncId: String): HttpResponse =
		accountRequest("delete", token, syncId)

	private fun storedProject() = database().serverDatabase.projectQueries
		.getProject(userId, TestDataSet1.project1.uuid.toString()).executeAsOneOrNull()

	@Test
	fun `a second device is told the project is busy, then syncs once the first finishes`(): Unit = runBlocking {
		val (laptop, desktop) = setUp("install-laptop", "install-desktop")

		client().apply {
			val first = projectSynchronizationBegan(userId, laptop, emptyState)

			assertBusy(projectSynchronizationBeganRequest(userId, desktop, emptyState))

			endSyncRequest(userId, laptop, first)
			val second = projectSynchronizationBegan(userId, desktop, emptyState)
			endSyncRequest(userId, desktop, second)
		}
	}

	@Test
	fun `a project sync waits on the account's own account sync`(): Unit = runBlocking {
		val (laptop) = setUp("install-laptop")

		client().apply {
			val accountSync = post(api("projects/$userId/begin_sync")) {
				headers {
					append(HAMMER_PROTOCOL_HEADER, HAMMER_PROTOCOL_VERSION.toString())
					append("Authorization", "Bearer ${laptop.auth}")
				}
			}
			assertEquals(HttpStatusCode.OK, accountSync.status)

			assertBusy(projectSynchronizationBeganRequest(userId, laptop, emptyState))
		}
	}

	@Test
	fun `a project sync carries on while another device runs the account sync`(): Unit = runBlocking {
		val (laptop, desktop) = setUp("install-laptop", "install-desktop")

		client().apply {
			val projectSync = projectSynchronizationBegan(userId, laptop, emptyState)
			beginAccountSync(desktop)

			val downloaded = downloadEntityRequest(userId, laptop, projectSync.syncId, 1, null)

			assertEquals(HttpStatusCode.OK, downloaded.status)
			endSyncRequest(userId, laptop, projectSync)
		}
	}

	@Test
	fun `the owner's delete waits on their own project sync on another device`(): Unit = runBlocking {
		val (laptop, desktop) = setUp("install-laptop", "install-desktop")

		client().apply {
			val projectSync = projectSynchronizationBegan(userId, laptop, emptyState)
			val accountSyncId = beginAccountSync(desktop)

			val refused = deleteProjectRequest(desktop, accountSyncId)

			assertEquals(HttpStatusCode.Conflict, refused.status)
			assertEquals(ApiErrorCode.PROJECT_SYNC_IN_PROGRESS, refused.body<HttpResponseError>().errorCode)
			assertNotNull(storedProject())

			endSyncRequest(userId, laptop, projectSync)
			assertEquals(HttpStatusCode.OK, deleteProjectRequest(desktop, accountSyncId).status)
			assertNull(storedProject())
		}
	}

	@Test
	fun `the owner's rename and move wait on their own project sync on another device`(): Unit = runBlocking {
		val (laptop, desktop) = setUp("install-laptop", "install-desktop")

		client().apply {
			val projectSync = projectSynchronizationBegan(userId, laptop, emptyState)
			val accountSyncId = beginAccountSync(desktop)

			val refused = listOf(
				accountRequest("rename", desktop, accountSyncId, "projectName" to "Renamed"),
				accountRequest("move", desktop, accountSyncId),
			)

			refused.forEach { response ->
				assertEquals(HttpStatusCode.Conflict, response.status)
				assertEquals(ApiErrorCode.PROJECT_SYNC_IN_PROGRESS, response.body<HttpResponseError>().errorCode)
			}
			assertEquals(TestDataSet1.project1.name, storedProject()?.name)

			endSyncRequest(userId, laptop, projectSync)
			val renamed = accountRequest("rename", desktop, accountSyncId, "projectName" to "Renamed")
			assertEquals(HttpStatusCode.OK, renamed.status)
			assertEquals(HttpStatusCode.OK, accountRequest("move", desktop, accountSyncId).status)
		}
	}
}
