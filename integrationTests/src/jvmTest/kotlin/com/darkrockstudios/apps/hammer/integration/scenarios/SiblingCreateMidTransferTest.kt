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
import kotlin.test.assertTrue

/**
 * A project sync that meets `410` creates its project in an account session of its own. The
 * account's other project sessions carry on while that session is open.
 */
class SiblingCreateMidTransferTest : RoundTripTestBase() {

	@Test
	@Timeout(value = 60)
	fun `a sync mid-transfer survives a sibling's create`() = runBlocking {
		val a = newClient("sibling A")
		assertTrue(a.syncNoConflict(), "A syncs the empty project")
		a.scope.get<NotesRepository>().apply {
			createNote("First")
			createNote("Second")
		}
		val b = newClient("sibling B")
		val uploadAnswered = holdUploadUntilCreate(a)

		val aSync = async { a.syncNoConflict() }
		val reachedUpload = select {
			uploadAnswered.transferring.onAwait { true }
			aSync.onAwait { false }
		}
		assertTrue(reachedUpload, "A's sync ended before its first upload")
		val bSync = async { b.syncNoConflict() }

		assertTrue(bSync.await(), "B creates its project and syncs")
		assertEquals(200, uploadAnswered.status.await())
		assertTrue(aSync.await(), "A's sync carries on through B's create")
		assertConverged("sibling A", a)
		assertConverged("sibling B", b)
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
