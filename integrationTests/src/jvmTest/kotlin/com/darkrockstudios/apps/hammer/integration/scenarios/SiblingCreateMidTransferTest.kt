package com.darkrockstudios.apps.hammer.integration.scenarios

import com.darkrockstudios.apps.hammer.common.data.notesrepository.NotesRepository
import com.darkrockstudios.apps.hammer.integration.HeadlessClient
import com.darkrockstudios.apps.hammer.integration.RoundTripTestBase
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.encodedPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.test.get
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A project sync that meets `410` creates its project in an account session of its own. While that
 * session is open, the server refuses the entity requests of the account's other project sessions.
 */
class SiblingCreateMidTransferTest : RoundTripTestBase() {

	@Test
	@Timeout(value = 60)
	fun `a sync refused mid-transfer by a sibling's create fails, and the next sync recovers`() = runBlocking {
		val a = newClient("sibling A")
		assertTrue(a.syncNoConflict(), "A syncs the empty project")
		a.scope.get<NotesRepository>().apply {
			createNote("First")
			createNote("Second")
		}
		val b = newClient("sibling B")
		val wire = tapWire()
		val uploadAnswered = holdUploadUntilCreate(a)

		val aSync = async { a.syncNoConflict() }
		val reachedUpload = select {
			uploadAnswered.transferring.onAwait { true }
			aSync.onAwait { false }
		}
		assertTrue(reachedUpload, "A's sync ended before its first upload")
		val bSync = async { b.syncNoConflict() }

		assertTrue(bSync.await(), "B creates its project and syncs")
		assertFalse(aSync.await(), "A's sync is refused mid-transfer")
		assertEquals(417, uploadAnswered.status.await())
		val aEnds = wire.calls.filter { it.path.contains("${a.projectDef.id.id}/end_sync") }
		assertEquals(listOf(200), aEnds.map { it.status })

		assertTrue(a.syncNoConflict(), "A retries")
		assertConverged("sibling A", a)
		assertResyncSilent(a)
	}

	private class HeldUpload {
		val transferring = CompletableDeferred<Unit>()
		val status = CompletableDeferred<Int>()
	}

	/** Holds [client]'s first upload until a project create is sent, then holds the create until the upload is answered. */
	private fun holdUploadUntilCreate(client: HeadlessClient): HeldUpload {
		val held = HeldUpload()
		val sessionOpen = CompletableDeferred<Unit>()
		get<HttpClient>().plugin(HttpSend).intercept { request ->
			val path = request.url.encodedPath
			val isHeldUpload = !held.transferring.isCompleted &&
				path.contains("${client.projectDef.id.id}/upload_entity/")
			when {
				isHeldUpload -> {
					held.transferring.complete(Unit)
					sessionOpen.await()
					execute(request).also { held.status.complete(it.response.status.value) }
				}

				path.endsWith("/projects/$userId/create") && !sessionOpen.isCompleted -> {
					sessionOpen.complete(Unit)
					held.status.await()
					execute(request)
				}

				else -> execute(request)
			}
		}
		return held
	}
}
