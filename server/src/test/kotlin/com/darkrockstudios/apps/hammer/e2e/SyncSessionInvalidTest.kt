package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.HAMMER_PROTOCOL_HEADER
import com.darkrockstudios.apps.hammer.base.http.HAMMER_PROTOCOL_VERSION
import com.darkrockstudios.apps.hammer.base.http.HEADER_ENTITY_TYPE
import com.darkrockstudios.apps.hammer.base.http.HEADER_SYNC_ID
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.base.http.Token
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData.createAuthToken
import com.darkrockstudios.apps.hammer.e2e.util.TestDataSet1
import com.darkrockstudios.apps.hammer.utils.SERVER_EMPTY
import com.darkrockstudios.apps.hammer.utils.createTestServer
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** A request whose sync id is no live session says so with `sync_session_invalid`, whatever the route. */
class SyncSessionInvalidTest : ProjectSyncTestBase() {

	private val userId = 1L
	private val unknownSyncId = "unknown-sync-id"
	private val projectPath get() = "project/$userId/${TestDataSet1.project1.uuid}"

	private suspend fun setUp(): Token {
		val database = database()
		createTestServer(SERVER_EMPTY, fileSystem, database)
		TestDataSet1.createFullDataset(database, encryptor())
		val token = createAuthToken(userId, "install-laptop", database = database, tokenHasher = tokenHasher())
		doStartServer()
		return token
	}

	private fun HttpRequestBuilder.authHeaders(token: Token, syncId: String) = headers {
		append(HAMMER_PROTOCOL_HEADER, HAMMER_PROTOCOL_VERSION.toString())
		append("Authorization", "Bearer ${token.auth}")
		append(HEADER_SYNC_ID, syncId)
	}

	private suspend fun assertSessionInvalid(response: HttpResponse) {
		assertEquals(HttpStatusCode.BadRequest, response.status)
		assertEquals(
			ApiErrorCode.SYNC_SESSION_INVALID,
			Json.decodeFromString<HttpResponseError>(response.bodyAsText()).errorCode,
		)
	}

	private suspend fun HttpClient.uploadRequest(token: Token, syncId: String): HttpResponse {
		val note = ApiProjectEntity.NoteEntity(id = 1000, content = "A note", created = Instant.parse("2026-01-01T00:00:00Z"))
		return post(api("$projectPath/upload_entity/${note.id}")) {
			authHeaders(token, syncId)
			headers { append(HEADER_ENTITY_TYPE, note.type.toString()) }
			contentType(ContentType.Application.Json)
			setBody(note)
		}
	}

	@Test
	fun `an upload with an unknown sync id`(): Unit = runBlocking {
		val token = setUp()

		client().apply {
			assertSessionInvalid(uploadRequest(token, unknownSyncId))
		}
	}

	@Test
	fun `a download with a session the same install has since replaced`(): Unit = runBlocking {
		val token = setUp()
		val emptyState = ClientEntityState(entities = emptySet())

		client().apply {
			val replaced = projectSynchronizationBegan(userId, token, emptyState)
			val current = projectSynchronizationBegan(userId, token, emptyState)

			assertSessionInvalid(downloadEntityRequest(userId, token, replaced.syncId, 1, null))
			endSyncRequest(userId, token, current)
		}
	}

	@Test
	fun `an entity delete with an unknown sync id`(): Unit = runBlocking {
		val token = setUp()

		client().apply {
			assertSessionInvalid(get(api("$projectPath/delete_entity/1")) { authHeaders(token, unknownSyncId) })
		}
	}

	@Test
	fun `a project end_sync with an unknown sync id`(): Unit = runBlocking {
		val token = setUp()

		client().apply {
			val response = post(api("$projectPath/end_sync")) {
				authHeaders(token, unknownSyncId)
				setBody(FormDataContent(Parameters.Empty))
			}
			assertSessionInvalid(response)
		}
	}

	@Test
	fun `an account rename and end_sync with an unknown sync id`(): Unit = runBlocking {
		val token = setUp()

		client().apply {
			val rename = post(api("projects/$userId/rename")) {
				authHeaders(token, unknownSyncId)
				parameter("projectId", TestDataSet1.project1.uuid)
				parameter("projectName", "Renamed")
			}
			assertSessionInvalid(rename)
			assertSessionInvalid(post(api("projects/$userId/end_sync")) { authHeaders(token, unknownSyncId) })
		}
	}

	@Test
	fun `an ideas request with an unknown sync id`(): Unit = runBlocking {
		val token = setUp()

		client().apply {
			assertSessionInvalid(post(api("ideas/$userId/state")) { authHeaders(token, unknownSyncId) })
		}
	}
}
