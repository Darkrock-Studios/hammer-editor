package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.EntityHash
import com.darkrockstudios.apps.hammer.base.http.Token
import com.darkrockstudios.apps.hammer.base.http.synchronizer.PropertyBagHasher
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData.createAuthToken
import com.darkrockstudios.apps.hammer.e2e.util.TestDataSet1
import com.darkrockstudios.apps.hammer.utils.SERVER_EMPTY
import com.darkrockstudios.apps.hammer.utils.createTestServer
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class NoteBagSyncTest : ProjectSyncTestBase() {

	private val userId = 1L
	private val red: PropertyBag = mapOf("board" to mapOf("color" to PropertyEntry("red", at = 1)))
	private val blue: PropertyBag = mapOf("board" to mapOf("color" to PropertyEntry("blue", at = 2)))
	private val note = TestDataSet1.user1Project1Entities.filterIsInstance<ApiProjectEntity.NoteEntity>().first()

	/** Runs [block] in a sync session in which the server's copy of [note] holds the [red] bag. */
	private fun withRedNote(block: suspend HttpClient.(authToken: Token, syncId: String) -> Unit): Unit = runBlocking {
		val database = database()
		createTestServer(SERVER_EMPTY, fileSystem, database)
		TestDataSet1.createFullDataset(database, encryptor())
		val authToken = createAuthToken(userId, "test-install-id", database = database, tokenHasher = tokenHasher())
		doStartServer()

		client().apply {
			val began = projectSynchronizationBegan(userId, authToken, clientState(bagHash = null))
			uploadEntityRequest(userId, authToken, began.syncId, note.copy(props = red), note.hash())
			block(authToken, began.syncId)
		}
	}

	private fun clientState(bagHash: String?) = ClientEntityState(
		TestDataSet1.user1Project1Entities.map {
			EntityHash(it.id, it.hash(), bagHash.takeIf { _ -> it is ApiProjectEntity.NoteEntity })
		}.toSet()
	)

	@Test
	fun `download is not modified when both hashes match`() = withRedNote { authToken, syncId ->
		val response = downloadEntityRequest(
			userId, authToken, syncId, note.id, note.hash(), PropertyBagHasher.hash(red),
		)
		assertEquals(HttpStatusCode.NotModified, response.status)
	}

	@Test
	fun `download sends the note when only its bag differs`() = withRedNote { authToken, syncId ->
		val response = downloadEntityRequest(
			userId, authToken, syncId, note.id, note.hash(), PropertyBagHasher.EMPTY,
		)
		assertEquals(HttpStatusCode.OK, response.status)
		assertEquals(note.copy(props = red), response.body<ApiProjectEntity.NoteEntity>())
	}

	@Test
	fun `download without a bag hash compares the note hash only`() = withRedNote { authToken, syncId ->
		val response = downloadEntityRequest(userId, authToken, syncId, note.id, note.hash())
		assertEquals(HttpStatusCode.NotModified, response.status)
	}

	@Test
	fun `begin sync lists a note whose bag differs only for a client that sent bag hashes`() =
		withRedNote { authToken, _ ->
			val aware = projectSynchronizationBegan(userId, authToken, clientState(PropertyBagHasher.EMPTY))
			assertEquals(listOf(note.id), aware.idSequence)

			val unaware = projectSynchronizationBegan(userId, authToken, clientState(bagHash = null))
			assertEquals(emptyList(), unaware.idSequence)
		}

	@Test
	fun `an edit without a bag keeps the stored one and a later bag merges in`() = withRedNote { authToken, syncId ->
		val edited = note.copy(content = "edited")
		uploadEntityRequest(userId, authToken, syncId, edited, note.hash())
		assertEquals(edited.copy(props = red), downloadEntity(userId, authToken, syncId, note.id, null))

		uploadEntityRequest(userId, authToken, syncId, edited.copy(props = blue), originalhash = "stale")
		assertEquals(edited.copy(props = blue), downloadEntity(userId, authToken, syncId, note.id, null))
	}
}
