package usecases

import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.account.AccountUseCase
import com.darkrockstudios.apps.hammer.common.data.account.ServerSetupResult
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.AuthTokens
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.FileAuthTokenDatasource
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.ServerSettingsFilesystemDatasource
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createHttpClient
import com.darkrockstudios.apps.hammer.common.dependencyinjection.url
import com.darkrockstudios.apps.hammer.common.server.ServerAccountApi
import com.darkrockstudios.apps.hammer.common.util.DeviceLocaleResolver
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okio.IOException
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import utils.BaseTest
import utils.InMemoryGlobalSettingsDatasource
import utils.TestStrRes
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Logging in with real settings files and the app's real HTTP client; only the server is fake. */
class AccountUseCaseReloginTest : BaseTest() {
	private lateinit var fileSystem: FakeFileSystem
	private lateinit var json: Json
	private lateinit var httpClient: HttpClient
	private lateinit var store: GlobalSettingsStore
	private lateinit var usecase: AccountUseCase

	private val requests = mutableListOf<HttpRequestData>()
	private var answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { token() }

	private val session = ServerSettings(
		ssl = true,
		url = "hammer.ink",
		email = "writer@example.com",
		userId = 1,
		bearerToken = "old-auth",
		refreshToken = "old-refresh",
	)

	@BeforeEach
	override fun setup() {
		super.setup()
		setupKoin(module { single { DeviceLocaleResolver() } })
		fileSystem = FakeFileSystem()
		json = createJsonSerializer()
		store = spyk(createStore())
		val engine = MockEngine { request ->
			requests += request
			answer(request)
		}
		httpClient = createHttpClient(store, json, object : HttpClientEngineFactory<MockEngineConfig> {
			override fun create(block: MockEngineConfig.() -> Unit): HttpClientEngine = engine
		})
		usecase = AccountUseCase(store, ServerAccountApi(httpClient, store, TestStrRes()), httpClient, TestStrRes())
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		httpClient.close()
	}

	private fun createStore(): GlobalSettingsStore {
		val settings = GlobalSettings(
			projectsDirectory = GlobalSettingsStore.defaultProjectDir().toString(),
			installId = "install",
		)
		return GlobalSettingsStore(
			InMemoryGlobalSettingsDatasource(settings),
			ServerSettingsFilesystemDatasource(fileSystem, json),
			FileAuthTokenDatasource(fileSystem, json),
		)
	}

	private fun MockRequestHandleScope.reply(status: HttpStatusCode, body: String) =
		respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

	private fun MockRequestHandleScope.token(userId: Long = 1) =
		reply(HttpStatusCode.OK, """{"userId":$userId,"auth":"new-auth","refresh":"new-refresh"}""")

	private fun MockRequestHandleScope.needsCode() = reply(
		HttpStatusCode.Unauthorized,
		"""{"error":"","displayMessage":"","errorCode":"mfa_required","mfa":{"token":"challenge","methods":["totp"]}}""",
	)

	private fun MockRequestHandleScope.needsTerms() =
		reply(HttpStatusCode.fromValue(451), """{"text":"Terms","version":"v1"}""")

	private fun MockRequestHandleScope.badPassword() = reply(
		HttpStatusCode.Unauthorized,
		"""{"error":"","displayMessage":"Wrong password","errorCode":"invalid_credentials"}""",
	)

	private suspend fun logIn(url: String = session.url, create: Boolean = false) =
		usecase.setupServer(url = url, email = session.email, password = "password", create = create)

	/** Runs [meanwhile] on another thread while [save] has checked the account but not yet saved the one for [url]. */
	private suspend fun CoroutineScope.duringSave(
		url: String,
		save: suspend () -> Unit,
		cancelSave: Boolean = false,
		meanwhile: () -> Unit,
	) {
		val saving = CompletableDeferred<Unit>()
		val resume = CountDownLatch(1)
		val finished = CompletableDeferred<Unit>()
		every { store.updateServerSettings(match { it.url == url }) } answers {
			if (saving.complete(Unit)) resume.await()
			callOriginal()
		}

		val saver = launch(Dispatchers.IO) { save() }
		try {
			saving.await()
			if (cancelSave) saver.cancel()
			thread { finished.completeWith(runCatching(meanwhile)) }.also {
				// It has either been held back or got through.
				while (it.state == Thread.State.RUNNABLE) Thread.onSpinWait()
			}
		} finally {
			resume.countDown()
		}
		saver.join()
		finished.await()
	}

	private suspend fun refreshTokens() {
		answer = { if ("/refresh_token/" in it.url.encodedPath) token() else reply(HttpStatusCode.Unauthorized, "") }
		httpClient.get { url(session, "/api/anything") }
	}

	/** What a login to [url] saves when the server answers with [token] for user 9. */
	private fun newSession(url: String) =
		session.copy(url = url, userId = 9, bearerToken = "new-auth", refreshToken = "new-refresh")

	/** [createStore] reads the files again, as a restart after the app was killed would. */
	private fun assertSaved(expected: ServerSettings?) {
		assertEquals(expected, store.serverSettings)
		assertEquals(expected, createStore().serverSettings)
	}

	@Test
	fun `The saved account stays in place while a login is running`() = runTest {
		store.updateServerSettings(session)
		var during: ServerSettings? = null
		answer = {
			during = store.serverSettings
			badPassword()
		}

		assertIs<ServerSetupResult.Failure>(logIn(url = "other.example.com"))

		assertEquals(session, during)
		assertEquals("other.example.com", requests.single().url.host)
		assertSaved(session)
	}

	@Test
	fun `An unreachable server keeps the saved account`() = runTest {
		store.updateServerSettings(session)
		answer = { throw IOException("Unreachable") }

		assertIs<ServerSetupResult.Failure>(logIn(url = "other.example.com"))

		assertSaved(session)
	}

	@Test
	fun `A login waiting on a sign-in code has saved nothing`() = runTest {
		store.updateServerSettings(session)
		answer = { needsCode() }

		assertIs<ServerSetupResult.MfaRequired>(logIn(url = "other.example.com"))

		assertSaved(session)
	}

	@Test
	fun `A first login waiting on a sign-in code leaves no server set up`() = runTest {
		answer = { needsCode() }

		assertIs<ServerSetupResult.MfaRequired>(logIn())

		assertSaved(null)
		assertFalse(store.serverIsSetup())
	}

	@Test
	fun `A first sign-up waiting on the terms leaves no server set up`() = runTest {
		answer = { needsTerms() }

		assertIs<ServerSetupResult.TermsRequired>(logIn(create = true))

		assertSaved(null)
		assertFalse(store.serverIsSetup())
	}

	@Test
	fun `The sign-in code goes to the server that asked for it`() = runTest {
		store.updateServerSettings(session)
		answer = { if (it.url.encodedPath.endsWith("/mfa")) token(userId = 9) else needsCode() }

		logIn(url = "other.example.com")
		assertIs<ServerSetupResult.Success>(usecase.completeMfa("123456"))

		assertEquals(listOf("other.example.com", "other.example.com"), requests.map { it.url.host })
		assertSaved(newSession("other.example.com"))
	}

	@Test
	fun `A login to another server never carries or refreshes the saved account's tokens`() = runTest {
		store.updateServerSettings(session)
		answer = { reply(HttpStatusCode.OK, "") }
		usecase.testAuth()
		assertEquals("Bearer old-auth", requests.single().headers[HttpHeaders.Authorization])
		requests.clear()

		answer = { badPassword() }
		assertIs<ServerSetupResult.Failure>(logIn(url = "other.example.com"))

		assertEquals(listOf("/api/account/login/"), requests.map { it.url.encodedPath })
		assertNull(requests.single().headers[HttpHeaders.Authorization])
	}

	@Test
	fun `A finished login saves the account and uses its tokens from then on`() = runTest {
		store.updateServerSettings(session)
		usecase.testAuth()
		answer = { token(userId = 9) }

		assertIs<ServerSetupResult.Success>(logIn(url = "other.example.com"))
		requests.clear()
		usecase.testAuth()

		assertTrue(store.serverIsSetup())
		assertSaved(newSession("other.example.com"))
		assertEquals("Bearer new-auth", requests.single().headers[HttpHeaders.Authorization])
		assertEquals(
			AuthTokens("old-auth", "old-refresh"),
			FileAuthTokenDatasource(fileSystem, json).get(session.url, session.userId),
			"The new account's tokens must not be filed under the old one",
		)
	}

	@Test
	fun `A refused token is refreshed and the request tried again`() = runTest {
		store.updateServerSettings(session)
		answer = {
			when {
				"/refresh_token/" in it.url.encodedPath -> token()
				it.headers[HttpHeaders.Authorization] == "Bearer new-auth" -> reply(HttpStatusCode.OK, "")
				else -> reply(HttpStatusCode.Unauthorized, "")
			}
		}

		assertTrue(usecase.testAuth())

		assertSaved(session.copy(bearerToken = "new-auth", refreshToken = "new-refresh"))
	}

	@Test
	fun `A token refresh for the old account does not touch an account logged in to meanwhile`() = runTest {
		store.updateServerSettings(session)
		val refreshing = CompletableDeferred<Unit>()
		val loggedIn = CompletableDeferred<Unit>()
		answer = {
			when {
				"/refresh_token/" in it.url.encodedPath -> {
					refreshing.complete(Unit)
					loggedIn.await()
					reply(HttpStatusCode.OK, """{"userId":1,"auth":"late-auth","refresh":"late-refresh"}""")
				}

				it.url.encodedPath.endsWith("/login/") -> token(userId = 9)
				else -> reply(HttpStatusCode.Unauthorized, "")
			}
		}

		val oldRequest = launch { usecase.testAuth() }
		refreshing.await()
		assertIs<ServerSetupResult.Success>(logIn(url = "other.example.com"))
		loggedIn.complete(Unit)
		oldRequest.join()

		assertSaved(newSession("other.example.com"))
		requests.clear()
		answer = { reply(HttpStatusCode.OK, "") }
		usecase.testAuth()
		assertEquals("Bearer new-auth", requests.single().headers[HttpHeaders.Authorization])
	}

	@Test
	fun `A token refresh sends its token only to the server it belongs to`() = runTest {
		store.updateServerSettings(session)
		answer = {
			if ("/refresh_token/" in it.url.encodedPath) {
				token()
			} else {
				// The account changes right after the refresh first looks at it.
				every { store.serverSettings } returnsMany listOf(session, newSession("other.example.com"))
				reply(HttpStatusCode.Unauthorized, "")
			}
		}

		httpClient.get { url(session, "/api/anything") }

		val refresh = requests.single { "/refresh_token/" in it.url.encodedPath }
		assertEquals(session.url, refresh.url.host)
		assertEquals(session.refreshToken, (refresh.body as FormDataContent).formData["refreshToken"])
	}

	@Test
	fun `A login cancelled while the server is answering saves nothing`() = runTest {
		store.updateServerSettings(session)
		val asked = CompletableDeferred<Unit>()
		answer = {
			asked.complete(Unit)
			awaitCancellation()
		}

		val login = launch { logIn(url = "other.example.com") }
		asked.await()
		login.cancelAndJoin()

		assertSaved(session)
	}

	@Test
	fun `A login cancelled while it is being saved does not replace the account saved after it`() = runTest {
		duringSave("first.example.com", save = { logIn(url = "first.example.com") }, cancelSave = true) {
			usecase.applyPairedSettings(newSession("second.example.com"))
		}

		assertSaved(newSession("second.example.com"))
	}

	@Test
	fun `A token refresh being saved does not replace a new account`() = runTest {
		store.updateServerSettings(session)

		duringSave(session.url, save = { refreshTokens() }) {
			usecase.applyPairedSettings(newSession("second.example.com"))
		}

		assertSaved(newSession("second.example.com"))
	}

	@Test
	fun `A token refresh being saved does not undo a sign-out`() = runTest {
		store.updateServerSettings(session)

		duringSave(session.url, save = { refreshTokens() }) { store.deleteServerSettings() }

		assertSaved(null)
	}

	@Test
	fun `Details left behind by an old failed login do not count as a server`() = runTest {
		store.updateServerSettings(session.copy(userId = -1, bearerToken = null, refreshToken = null))

		val restarted = createStore()

		assertNull(restarted.serverSettings)
		assertFalse(restarted.serverIsSetup())
	}
}
