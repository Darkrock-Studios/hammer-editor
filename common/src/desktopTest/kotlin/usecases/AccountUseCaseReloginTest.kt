package usecases

import com.darkrockstudios.apps.hammer.base.http.ApiErrorCode
import com.darkrockstudios.apps.hammer.base.http.HttpResponseError
import com.darkrockstudios.apps.hammer.base.http.MfaChallenge
import com.darkrockstudios.apps.hammer.base.http.MfaMethod
import com.darkrockstudios.apps.hammer.base.http.TermsOfServiceChallenge
import com.darkrockstudios.apps.hammer.base.http.Token
import com.darkrockstudios.apps.hammer.base.http.createJsonSerializer
import com.darkrockstudios.apps.hammer.common.data.account.AccountUseCase
import com.darkrockstudios.apps.hammer.common.data.account.ServerSetupResult
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettingsStore
import com.darkrockstudios.apps.hammer.common.data.globalsettings.ServerSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.FileAuthTokenDatasource
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.GlobalSettingsDatasource
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.PersistedServerSettings
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.ServerSettingsDatasource
import com.darkrockstudios.apps.hammer.common.data.globalsettings.datasource.ServerSettingsFilesystemDatasource
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.server.HttpFailureException
import com.darkrockstudios.apps.hammer.common.server.MfaRequiredException
import com.darkrockstudios.apps.hammer.common.server.ServerAccountApi
import com.darkrockstudios.apps.hammer.common.server.TermsOfServiceRequiredException
import io.ktor.client.HttpClient
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okio.IOException
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import utils.BaseTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Setting up a server again on an install that is already signed in, against a real settings store. */
class AccountUseCaseReloginTest : BaseTest() {
	private lateinit var fileSystem: FakeFileSystem
	private lateinit var json: Json
	private lateinit var httpClient: HttpClient
	private lateinit var accountApi: ServerAccountApi
	private lateinit var store: GlobalSettingsStore
	private lateinit var usecase: AccountUseCase

	private val session = ServerSettings(
		ssl = true,
		url = "hammer.ink",
		email = "writer@example.com",
		userId = 1,
		bearerToken = "old-auth",
		refreshToken = "old-refresh",
	)
	private val mfaChallenge = MfaChallenge(token = "challenge-token", methods = listOf(MfaMethod.TOTP))
	private val termsChallenge = TermsOfServiceChallenge(text = "Terms", version = "v1")

	@BeforeEach
	override fun setup() {
		super.setup()
		fileSystem = FakeFileSystem()
		json = createJsonSerializer()
		httpClient = HttpClient()
		accountApi = mockk()
		store = createStore()
		usecase = AccountUseCase(store, accountApi, httpClient, mockk(relaxed = true))
	}

	@AfterEach
	override fun tearDown() {
		super.tearDown()
		httpClient.close()
	}

	/** Set by a test to act before an account is written. */
	private var onStore: (PersistedServerSettings) -> Unit = {}

	private fun createStore(): GlobalSettingsStore {
		val files = ServerSettingsFilesystemDatasource(fileSystem, json)
		val serverSettingsDatasource = object : ServerSettingsDatasource by files {
			override fun storeServerSettings(settings: PersistedServerSettings, projectsDir: HPath) {
				onStore(settings)
				files.storeServerSettings(settings, projectsDir)
			}
		}
		val globalSettingsDatasource = mockk<GlobalSettingsDatasource>()
		every { globalSettingsDatasource.loadSettings() } returns GlobalSettings(
			projectsDirectory = GlobalSettingsStore.defaultProjectDir().toString(),
			installId = "install",
		)
		return GlobalSettingsStore(
			globalSettingsDatasource,
			serverSettingsDatasource,
			FileAuthTokenDatasource(fileSystem, json),
		)
	}

	private suspend fun logIn(url: String = session.url) =
		usecase.setupServer(url = url, email = session.email, password = "password", create = false)

	private fun loginAnswers(result: Result<Token>) {
		coEvery { accountApi.login(any(), any(), any()) } returns result
	}

	private fun assertSessionKept() {
		assertEquals(session, store.serverSettings)
		assertEquals(session, createStore().serverSettings, "The session should survive a restart")
	}

	@Test
	fun `A failed re-login keeps the existing session`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(IOException()))

		assertIs<ServerSetupResult.Failure>(logIn())

		assertSessionKept()
	}

	@Test
	fun `A failed login to another server keeps the existing session`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(IOException()))

		assertIs<ServerSetupResult.Failure>(logIn(url = "other.example.com"))

		assertSessionKept()
	}

	@Test
	fun `A failed re-login keeps a server whose tokens are missing`() = runTest {
		val expired = session.copy(bearerToken = null, refreshToken = null)
		store.updateServerSettings(expired)
		loginAnswers(Result.failure(IOException()))

		logIn()

		assertEquals(expired, store.serverSettings)
	}

	@Test
	fun `A re-login that fails at the second factor keeps the existing session`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(MfaRequiredException(mfaChallenge)))
		coEvery { accountApi.loginMfa(any(), any(), any()) } returns Result.failure(
			HttpFailureException(
				statusCode = HttpStatusCode.Unauthorized,
				error = HttpResponseError("Failed", "Pending deletion", ApiErrorCode.ACCOUNT_PENDING_DELETION),
			)
		)

		logIn()
		assertIs<ServerSetupResult.Failure>(usecase.completeMfa("123456"))

		assertSessionKept()
	}

	@Test
	fun `Abandoning a re-login at the second factor keeps the existing session`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(MfaRequiredException(mfaChallenge)))

		logIn()
		usecase.abandonSetup()

		assertSessionKept()
	}

	@Test
	fun `A retry after the terms challenge still restores the original session`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(TermsOfServiceRequiredException(termsChallenge)))
		logIn()
		loginAnswers(Result.failure(IOException()))

		assertIs<ServerSetupResult.Failure>(logIn())

		assertSessionKept()
	}

	@Test
	fun `A restore that fails can be tried again`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(MfaRequiredException(mfaChallenge)))
		logIn()

		onStore = { throw IOException("Disk full") }
		assertFailsWith<IOException> { usecase.abandonSetup() }
		onStore = {}
		usecase.abandonSetup()

		assertSessionKept()
	}

	@Test
	fun `Abandoning while the provisional settings are being written keeps the existing session`() = runBlocking<Unit> {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(MfaRequiredException(mfaChallenge)))
		val writing = CountDownLatch(1)
		val finishWrite = CountDownLatch(1)
		onStore = {
			if (it.userId < 0) {
				writing.countDown()
				finishWrite.await(10, TimeUnit.SECONDS)
			}
		}

		val setup = launch(Dispatchers.IO) { logIn() }
		assertTrue(writing.await(10, TimeUnit.SECONDS), "The setup should reach the provisional write")
		setup.cancel()
		val abandon = thread { usecase.abandonSetup() }
		// Long enough for an abandon that does not wait for the write to finish before it.
		abandon.join(200)
		finishWrite.countDown()
		abandon.join(10_000)
		setup.join()

		assertSessionKept()
	}

	@Test
	fun `A setup cancelled before it writes leaves the existing session alone`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(MfaRequiredException(mfaChallenge)))

		launch {
			coroutineContext.cancel()
			logIn()
		}.join()

		assertSessionKept()
	}

	@Test
	fun `Abandoning after a successful login keeps the new session`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.success(Token(1, "new-auth", "new-refresh")))

		assertIs<ServerSetupResult.Success>(logIn())
		usecase.abandonSetup()

		assertEquals(session.copy(bearerToken = "new-auth", refreshToken = "new-refresh"), store.serverSettings)
	}

	@Test
	fun `A failed first login leaves no server behind`() = runTest {
		loginAnswers(Result.failure(IOException()))

		assertIs<ServerSetupResult.Failure>(logIn())

		assertNull(store.serverSettings)
		assertNull(createStore().serverSettings)
	}

	@Test
	fun `A server removed since the last attempt is not brought back`() = runTest {
		store.updateServerSettings(session)
		loginAnswers(Result.failure(IOException()))
		logIn()
		store.deleteServerSettings()

		logIn()

		assertNull(store.serverSettings)
	}
}
