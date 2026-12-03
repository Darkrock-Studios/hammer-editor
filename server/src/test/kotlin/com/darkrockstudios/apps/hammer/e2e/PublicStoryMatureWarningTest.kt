package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ApiSceneType
import com.darkrockstudios.apps.hammer.e2e.util.E2eTestData
import com.darkrockstudios.apps.hammer.e2e.util.TestProject
import com.darkrockstudios.apps.hammer.e2e.util.WebEndToEndTest
import com.darkrockstudios.apps.hammer.frontend.COOKIE_MATURE_ACCEPTED_SESSION
import com.darkrockstudios.apps.hammer.frontend.MAX_MATURE_ACCEPTED
import com.darkrockstudios.apps.hammer.frontend.utils.ProjectName
import com.darkrockstudios.apps.hammer.monitoring.StoryReaderCollector
import com.darkrockstudios.apps.hammer.utils.TestClock
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.cookies.cookies
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.setCookie
import korlibs.crypto.encoding.Base64
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.koin.core.context.GlobalContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * The author's per-story mature content warning. While it is on, every public request for the story
 * is answered with the warning page, which carries nothing of the story but its title and pen name,
 * until the reader says they are 18 or over.
 */
class PublicStoryMatureWarningTest : WebEndToEndTest() {

	override val serverConfig = ServerConfig(communityEnabled = true)

	private val testClock = TestClock(Clock.System)

	/** Runs once, the next time the private share lookup reads the clock: just before it reads the shares by name. */
	private var beforeShareRead: (() -> Unit)? = null

	override val clock: Clock = object : Clock {
		override fun now(): Instant {
			val hook = beforeShareRead
			if (hook != null && Thread.currentThread().stackTrace.any { it.methodName == "findUnlockedShare" }) {
				beforeShareRead = null
				hook()
			}
			return testClock.now()
		}
	}

	private val email = "jane@test.com"
	private val coAuthorEmail = "co@test.com"
	private val otherEmail = "sam@test.com"
	private val password = "password123!@#"
	private val penName = "JaneAuthor"
	private val projectNameText = "Insurgency"
	private val projectUuid = Uuid.random()
	private val segment = ProjectName.projectSegment(projectNameText, projectUuid.toString())
	private val sharePassword = "hunter2-xyzzy"

	/** Distinctive prose, so its absence from a page means something. */
	private val proseText = "The road north was paved with bones."

	private val png = java.util.Base64.getDecoder().decode(
		"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="
	)

	private fun userId(email: String = this.email): Long =
		database().serverDatabase.accountQueries.findAccount(email).executeAsOne().id

	private fun projectRowId(name: String = projectNameText): Long =
		database().serverDatabase.projectQueries.findProjectByName(userId(), name).executeAsOne().id

	private fun storyPath(query: String = ""): String = route("a/$penName/$segment$query")

	/** The prose shows image 10; the cover is image 11, so the story opens on the cover. */
	private fun seedStory() = runBlocking {
		seedWhitelistedAccount(email, password, penName = penName)
		E2eTestData.createProject(TestProject(name = projectNameText, uuid = projectUuid, userId = userId()), database())
		insert(
			ApiProjectEntity.SceneEntity(
				id = 1,
				sceneType = ApiSceneType.Scene,
				order = 0,
				name = "Arrival",
				path = listOf(0),
				content = "$proseText\n\n![Map](hammer://image/10)",
			)
		)
		insert(image(10, "Map"))
		insert(image(11, "Cover"))
		database().serverDatabase.projectDataQueries.upsert(
			userId = userId(),
			projectId = projectRowId(),
			content = """{"coverImageId":11}""",
			hash = "hash-cover",
			updatedAt = Clock.System.now(),
		)
	}

	private fun image(id: Int, name: String) = ApiProjectEntity.ImageEntity(
		id = id,
		name = name,
		fileExtension = "png",
		base64 = Base64.encode(png, url = true),
	)

	private fun insert(entity: ApiProjectEntity) =
		E2eTestData.insertEntity(userId(), projectRowId(), entity, database(), encryptor())

	private fun grantAccess(password: String?, projectId: Long = projectRowId()) {
		database().serverDatabase.projectAccessQueries.insertAccessReturningId(
			project_id = projectId,
			access_password = password,
			expires_at = null,
		).executeAsOne()
	}

	private val warnings get() = database().serverDatabase.storyMatureWarningQueries

	private fun isMature(): Boolean = warnings.isOn(projectRowId()).executeAsOne()

	private fun setMature(name: String = projectNameText) {
		warnings.setOn(projectRowId(name))
	}

	/** The cookie header a browser holds after accepting the warning on [path]. */
	private suspend fun acceptedCookie(path: String = storyPath()): String {
		val response = noRedirects().use { it.acceptWarning(path = path) }
		val cookie = assertNotNull(response.setCookie().singleOrNull { it.name == COOKIE_MATURE_ACCEPTED_SESSION })
		return "${cookie.name}=${cookie.value}"
	}

	private fun HttpRequestBuilder.withCookie(cookie: String) {
		header(HttpHeaders.Cookie, cookie)
	}

	/** The page with Mustache's attribute escaping undone, so links read as written. */
	private suspend fun HttpResponse.page(): String = bodyAsText().replace("&#61;", "=").replace("&amp;", "&")

	private fun noRedirects() = HttpClient { followRedirects = false }

	private fun browser() = HttpClient { install(HttpCookies) }

	private fun isWarning(page: String) = page.contains("id=\"age-warning-accept\"")

	private fun recordedReads() = GlobalContext.get().get<StoryReaderCollector>().drainToKeys()

	/** The signed image link [imageId] on [page], made absolute. */
	private fun imageUrl(page: String, imageId: Int): String {
		val src = assertNotNull(Regex("""src="([^"]*/image/$imageId\?s=[^"]*)"""").find(page), page)
		return route(src.groupValues[1].removePrefix("/"))
	}

	private suspend fun HttpClient.acceptWarning(
		form: String = "",
		path: String = storyPath(),
		headers: HttpRequestBuilder.() -> Unit = {},
	): HttpResponse =
		post("$path/age-ok") {
			contentType(ContentType.Application.FormUrlEncoded)
			setBody(form)
			headers()
		}

	// The warning page

	@Test
	fun `the warning page shows the title and pen name and nothing of the story`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()

		for (query in listOf("", "?page=1")) {
			val response = client().get(storyPath(query))
			assertEquals(HttpStatusCode.OK, response.status)
			val page = response.page()
			assertTrue(isWarning(page), page)
			assertTrue(page.contains(projectNameText))
			assertTrue(page.contains(penName))
			assertTrue(page.contains("This story contains material that may be unsuitable for persons under the age of 18."))
			assertTrue(page.contains(">STOP<"), page)
			assertTrue(page.contains("18 OR OVER"), page)
			assertTrue(page.contains("<title>$projectNameText · $penName — Hammer</title>"), page)

			assertFalse(page.contains(proseText), "no story text")
			assertFalse(page.contains("Arrival"), "no scene titles")
			assertFalse(page.contains("/image/"), "no image links, the cover included")
			assertFalse(page.contains("/og/s/"), "no story preview card")
			assertFalse(page.contains("story-kudos-slot"), "no kudos")
			assertFalse(page.contains("story-reader.js"), "no read beacon")
			assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
			assertNull(response.headers[HttpHeaders.ETag])
		}
	}

	@Test
	fun `the warning page links STOP to the home page and keeps the page asked for`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()

		val page = client().get(storyPath("?page=2")).page()
		assertTrue(page.contains("<a href=\"/\" id=\"age-warning-stop\""), page)
		assertTrue(page.contains("/assets/js/story-age-warning.js"), page)
		assertTrue(page.contains("action=\"/a/$penName/$segment/age-ok\""), page)
		assertTrue(page.contains("<input type=\"hidden\" name=\"page\" value=\"2\">"), page)

		val script = client().get(route("assets/js/story-age-warning.js"))
		assertEquals(HttpStatusCode.OK, script.status)
		assertTrue(script.bodyAsText().contains("history.back()"))
	}

	@Test
	fun `a story without the warning is shown as before`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)

		val page = client().get(storyPath("?page=1")).page()
		assertFalse(isWarning(page))
		assertTrue(page.contains(proseText), page)
	}

	@Test
	fun `a story that doesn't exist is still not found`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		setMature() // flagged, but never published or shared

		assertEquals(HttpStatusCode.NotFound, client().get(storyPath()).status)
	}

	// Everything behind the page

	@Test
	fun `images, the read beacon and kudos are refused without the cookie`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)

		val proseImage = imageUrl(client().get(storyPath("?page=1")).page(), 10)
		val cover = imageUrl(client().get(storyPath()).page(), 11)
		assertEquals(HttpStatusCode.OK, client().get(proseImage).status)
		assertEquals(HttpStatusCode.OK, client().get(cover).status)
		setMature()

		// Without the cookie
		assertEquals(HttpStatusCode.NotFound, client().get(proseImage).status)
		assertEquals(HttpStatusCode.NotFound, client().get(cover).status)

		recordedReads()
		assertEquals(HttpStatusCode.NoContent, client().post(storyPath("/read")).status)
		assertEquals(0, recordedReads().size, "no read is counted")

		val fragment = client().get(storyPath("/kudos")) { header("HX-Request", "true") }
		assertEquals(HttpStatusCode.NoContent, fragment.status)
		val send = client().post(storyPath("/kudos")) {
			header("HX-Request", "true")
			contentType(ContentType.Application.FormUrlEncoded)
			setBody("kind=prose")
		}
		assertEquals(HttpStatusCode.NotFound, send.status)

		// With it
		val cookie = acceptedCookie()
		assertEquals(HttpStatusCode.OK, client().get(proseImage) { withCookie(cookie) }.status)
		assertEquals(HttpStatusCode.OK, client().get(cover) { withCookie(cookie) }.status)
		client().post(storyPath("/read")) { withCookie(cookie) }
		assertEquals(1, recordedReads().size)
		val unlocked = client().get(storyPath("/kudos")) {
			header("HX-Request", "true")
			withCookie(cookie)
		}
		assertEquals(HttpStatusCode.OK, unlocked.status)
	}

	// Accepting

	@Test
	fun `accepting sets the cookie and goes back to the same page`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()

		val response = noRedirects().use { it.acceptWarning("page=1") }

		assertEquals(HttpStatusCode.SeeOther, response.status)
		assertEquals("/a/$penName/$segment?page=1", response.headers[HttpHeaders.Location])
		val cookie = assertNotNull(response.setCookie().singleOrNull { it.name == COOKIE_MATURE_ACCEPTED_SESSION })
		assertEquals(30 * 24 * 60 * 60, cookie.maxAge)
		assertEquals("/a/", cookie.path)
		assertTrue(cookie.httpOnly)
		val header = response.headers.getAll(HttpHeaders.SetCookie).orEmpty()
			.single { it.startsWith("$COOKIE_MATURE_ACCEPTED_SESSION=") }
		assertTrue(header.contains("SameSite=Lax", ignoreCase = true), header)
		assertFalse(cookie.value.contains(projectUuid.toString()), "the cookie is opaque")

		val page = client().get(storyPath("?page=1")) { withCookie("${cookie.name}=${cookie.value}") }.page()
		assertFalse(isWarning(page))
		assertTrue(page.contains(proseText), page)
	}

	@Test
	fun `a browser that accepts lands on the story and keeps it`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()

		browser().use { reader ->
			assertTrue(isWarning(reader.get(storyPath("?page=1")).page()))
			// The client follows a redirect only from a GET, so the 303 is followed here.
			val accepted = reader.acceptWarning("page=1")
			assertEquals(HttpStatusCode.SeeOther, accepted.status)
			val location = assertNotNull(accepted.headers[HttpHeaders.Location])
			assertTrue(reader.get(route(location.removePrefix("/"))).page().contains(proseText))
			assertFalse(isWarning(reader.get(storyPath()).page()), "the cover too")
		}
	}

	@Test
	fun `the return address is always the story's own`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()

		noRedirects().use { client ->
			val hostile = client.acceptWarning("page=-3&return=https%3A%2F%2Fevil.example%2F&next=%2F%2Fevil.example")
			assertEquals(HttpStatusCode.SeeOther, hostile.status)
			assertEquals("/a/$penName/$segment", hostile.headers[HttpHeaders.Location])

			val notANumber = client.acceptWarning("page=%2F%2Fevil.example")
			assertEquals("/a/$penName/$segment", notANumber.headers[HttpHeaders.Location])

			val missing = client.acceptWarning(path = route("a/$penName/${ProjectName.projectSegment("Nope", Uuid.random().toString())}"))
			assertEquals(HttpStatusCode.NotFound, missing.status)
			assertTrue(missing.setCookie().none { it.name == COOKIE_MATURE_ACCEPTED_SESSION })
		}
	}

	@Test
	fun `a cookie for another story doesn't open this one`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()
		val otherUuid = Uuid.random()
		val otherName = "Other Story"
		E2eTestData.createProject(TestProject(name = otherName, uuid = otherUuid, userId = userId()), database())
		grantAccess(password = null, projectId = projectRowId(otherName))
		setMature(otherName)

		val otherCookie = acceptedCookie(route("a/$penName/${ProjectName.projectSegment(otherName, otherUuid.toString())}"))
		val page = client().get(storyPath()) { withCookie(otherCookie) }.page()
		assertTrue(isWarning(page))
	}

	@Test
	fun `a forged cookie opens nothing`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()

		val page = client().get(storyPath()) { withCookie("$COOKIE_MATURE_ACCEPTED_SESSION=00ff00ff/00ff00ff") }.page()
		assertTrue(isWarning(page))
	}

	@Test
	fun `an acceptance lapses after 30 days`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()
		val cookie = acceptedCookie()

		testClock.advanceTime(29.days)
		assertFalse(isWarning(client().get(storyPath()) { withCookie(cookie) }.page()))
		testClock.advanceTime(2.days)
		assertTrue(isWarning(client().get(storyPath()) { withCookie(cookie) }.page()))
	}

	@Test
	fun `the cookie keeps the newest acceptances inside the browsers' size limit`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()
		val stories = (1..MAX_MATURE_ACCEPTED).map { n ->
			val uuid = Uuid.random()
			val name = "Story $n"
			E2eTestData.createProject(TestProject(name = name, uuid = uuid, userId = userId()), database())
			grantAccess(password = null, projectId = projectRowId(name))
			setMature(name)
			route("a/$penName/${ProjectName.projectSegment(name, uuid.toString())}")
		}

		HttpClient {
			install(HttpCookies)
			followRedirects = false
		}.use { reader ->
			reader.acceptWarning()
			stories.forEach { reader.acceptWarning(path = it) }

			val cookie = assertNotNull(reader.cookies(storyPath()).singleOrNull { it.name == COOKIE_MATURE_ACCEPTED_SESSION })
			assertTrue(cookie.value.length < 4000, "mature cookie is ${cookie.value.length} bytes")
			assertTrue(isWarning(reader.get(storyPath()).page()), "the oldest went first")
			stories.forEach { assertFalse(isWarning(reader.get(it).page()), it) }
		}
	}

	// Cross-site posts

	@Test
	fun `another site can't accept the warning for a visitor`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()

		noRedirects().use { client ->
			val crossSite = client.acceptWarning { header("Sec-Fetch-Site", "cross-site") }
			assertEquals(HttpStatusCode.Forbidden, crossSite.status)
			assertTrue(crossSite.setCookie().none { it.name == COOKIE_MATURE_ACCEPTED_SESSION })

			val sameSite = client.acceptWarning { header("Sec-Fetch-Site", "same-site") }
			assertEquals(HttpStatusCode.Forbidden, sameSite.status)

			val foreignOrigin = client.acceptWarning { header(HttpHeaders.Origin, "https://evil.example") }
			assertEquals(HttpStatusCode.Forbidden, foreignOrigin.status)
			assertTrue(foreignOrigin.setCookie().none { it.name == COOKIE_MATURE_ACCEPTED_SESSION })

			val opaqueOrigin = client.acceptWarning { header(HttpHeaders.Origin, "null") }
			assertEquals(HttpStatusCode.Forbidden, opaqueOrigin.status)
		}
	}

	@Test
	fun `the warning page's own post is accepted`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()

		noRedirects().use { client ->
			val sameOrigin = client.acceptWarning { header("Sec-Fetch-Site", "same-origin") }
			assertEquals(HttpStatusCode.SeeOther, sameOrigin.status)
			assertTrue(sameOrigin.setCookie().any { it.name == COOKIE_MATURE_ACCEPTED_SESSION })

			val ownOrigin = client.acceptWarning { header(HttpHeaders.Origin, route("").removeSuffix("/")) }
			assertEquals(HttpStatusCode.SeeOther, ownOrigin.status)
			assertTrue(ownOrigin.setCookie().any { it.name == COOKIE_MATURE_ACCEPTED_SESSION })
		}
	}

	@Test
	fun `a held copy of the story is never confirmed to a reader without the cookie`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)

		val etag = assertNotNull(client().get(storyPath("?page=1")).headers[HttpHeaders.ETag])
		setMature()

		val unaccepted = client().get(storyPath("?page=1")) { header(HttpHeaders.IfNoneMatch, etag) }
		assertEquals(HttpStatusCode.OK, unaccepted.status)
		assertTrue(isWarning(unaccepted.page()))
	}

	// Who skips it

	@Test
	fun `the owner and a co-author never see the warning, another reader does`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		setMature()
		seedWhitelistedAccount(coAuthorEmail, password)
		seedWhitelistedAccount(otherEmail, password)
		database().serverDatabase.projectMemberQueries.insertMember(projectRowId(), userId(coAuthorEmail))

		login(email, password).use { owner ->
			val page = owner.get(storyPath("?page=1")).page()
			assertFalse(isWarning(page))
			assertTrue(page.contains(proseText))
			assertEquals(HttpStatusCode.OK, owner.get(imageUrl(page, 10)).status)
		}
		login(coAuthorEmail, password).use { coAuthor ->
			val page = coAuthor.get(storyPath("?page=1")).page()
			assertFalse(isWarning(page))
			assertTrue(page.contains(proseText))
		}
		login(otherEmail, password).use { other ->
			val page = other.get(storyPath("?page=1")).page()
			assertTrue(isWarning(page))
			assertFalse(page.contains(proseText))
		}
	}

	// With a password share

	@Test
	fun `a private share asks for the age first, then the password`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = sharePassword)
		setMature()

		val first = client().get(storyPath("?page=1")).page()
		assertTrue(isWarning(first), first)
		assertFalse(first.contains("name=\"password\""), "the password form comes second")

		HttpClient {
			install(HttpCookies)
			followRedirects = false
		}.use { reader ->
			assertEquals(HttpStatusCode.SeeOther, reader.acceptWarning("page=1").status)
			val form = reader.get(storyPath("?page=1")).page()
			assertFalse(isWarning(form))
			assertTrue(form.contains("name=\"password\""), form)

			val unlocked = reader.post(storyPath()) {
				header("HX-Request", "true")
				contentType(ContentType.Application.FormUrlEncoded)
				setBody("password=$sharePassword&page=1")
			}
			assertEquals("/a/$penName/$segment?page=1", unlocked.headers["HX-Redirect"])
			val story = reader.get(storyPath("?page=1")).page()
			assertTrue(story.contains(proseText), story)
		}
	}

	@Test
	fun `an old link with the share password unlocks the share, then asks the age`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = sharePassword)
		setMature()

		browser().use { reader ->
			// The link unlocks the share and moves to the clean address, where the warning waits.
			val landed = reader.get(storyPath("?p=$sharePassword&page=1"))
			val page = landed.page()
			assertTrue(isWarning(page), page)
			assertFalse(page.contains(proseText))
			assertFalse(page.contains(sharePassword), "the password isn't carried on")

			reader.acceptWarning("page=1")
			// No password form: the link already unlocked the share.
			val story = reader.get(storyPath("?page=1")).page()
			assertTrue(story.contains(proseText), story)
		}
	}

	@Test
	fun `a private share's images and beacon stay shut until the warning is accepted`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = sharePassword)

		browser().use { reader ->
			val page = reader.get(storyPath("?p=$sharePassword&page=1")).page()
			val image = imageUrl(page, 10)
			assertEquals(HttpStatusCode.OK, reader.get(image).status)
			setMature()

			assertTrue(isWarning(reader.get(storyPath("?page=1")).page()), "the share cookie alone is not enough")
			assertEquals(HttpStatusCode.NotFound, reader.get(image).status)
			recordedReads()
			reader.post(storyPath("/read"))
			assertEquals(0, recordedReads().size)

			reader.acceptWarning("page=1")
			assertEquals(HttpStatusCode.OK, reader.get(image).status)
			assertTrue(reader.get(storyPath("?page=1")).page().contains(proseText))
		}
	}

	@Test
	fun `the warning follows the story served when a rename lands between the two lookups`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = "tame-share")
		val flaggedName = "Other Story"
		val flaggedUuid = Uuid.random()
		val flaggedProse = "Only the flagged story says this."
		E2eTestData.createProject(TestProject(name = flaggedName, uuid = flaggedUuid, userId = userId()), database())
		E2eTestData.insertEntity(
			userId(),
			projectRowId(flaggedName),
			ApiProjectEntity.SceneEntity(
				id = 1,
				sceneType = ApiSceneType.Scene,
				order = 0,
				name = "Elsewhere",
				path = listOf(0),
				content = flaggedProse,
			),
			database(),
			encryptor(),
		)
		grantAccess(password = sharePassword, projectId = projectRowId(flaggedName))
		setMature(flaggedName)

		HttpClient {
			install(HttpCookies)
			followRedirects = false
		}.use { reader ->
			// The reader holds the flagged story's share, but hasn't accepted its warning.
			reader.post(route("a/$penName/${ProjectName.projectSegment(flaggedName, flaggedUuid.toString())}")) {
				header("HX-Request", "true")
				contentType(ContentType.Application.FormUrlEncoded)
				setBody("password=$sharePassword&page=1")
			}

			// The URL names the unflagged story; by the time its name is looked up, the flagged one has it.
			val projects = database().serverDatabase.projectQueries
			beforeShareRead = {
				projects.updateProjectName(name = "$projectNameText Old", userId = userId(), uuid = projectUuid.toString())
				projects.updateProjectName(name = projectNameText, userId = userId(), uuid = flaggedUuid.toString())
			}
			val page = reader.get(storyPath("?page=1")).page()

			assertNull(beforeShareRead)
			assertFalse(page.contains(flaggedProse))
			assertTrue(isWarning(page), page)
		}
	}

	// The "18+" marks

	@Test
	fun `the feed and the author page mark only the stories with the warning`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		database().serverDatabase.accountQueries.updateCommunityMember(community_member = true, id = userId())
		val tameName = "Gardening"
		E2eTestData.createProject(TestProject(name = tameName, uuid = Uuid.random(), userId = userId()), database())
		grantAccess(password = null)
		grantAccess(password = null, projectId = projectRowId(tameName))

		val badge = "class=\"mature-badge\""
		assertFalse(client().get(route("community/feed")).page().contains(badge))
		assertFalse(client().get(route("a/$penName")).page().contains(badge))
		setMature()

		val feed = client().get(route("community/feed")).page()
		val feedEntries = Regex("""<article class="story-entry">.*?</article>""", RegexOption.DOT_MATCHES_ALL)
			.findAll(feed).map { it.value }.toList()
		assertEquals(2, feedEntries.size, feed)
		assertTrue(feedEntries.single { it.contains(projectNameText) }.contains(badge))
		assertFalse(feedEntries.single { it.contains(tameName) }.contains(badge))
		assertTrue(feed.contains(">18+</span>"))

		val author = client().get(route("a/$penName")).page()
		val cards = Regex("""<h2 class="card__title">.*?</h2>""", RegexOption.DOT_MATCHES_ALL)
			.findAll(author).map { it.value }.toList()
		assertEquals(2, cards.size, author)
		assertTrue(cards.single { it.contains(projectNameText) }.contains(badge))
		assertFalse(cards.single { it.contains(tameName) }.contains(badge))
	}

	// The owner's setting

	private suspend fun HttpClient.postMature(body: String): HttpResponse =
		post(route("story/$segment/mature-warning")) {
			header("HX-Request", "true")
			contentType(ContentType.Application.FormUrlEncoded)
			setBody(body)
		}

	@Test
	fun `the author can set and clear the warning from the story page`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)

		login(email, password).use { author ->
			val page = author.get(route("story/$segment")).page()
			assertTrue(page.contains("id=\"mature-warning-setting\""), page)
			assertTrue(page.contains("Mature content warning"))
			assertFalse(Regex("""id="mature-warning-input"[^>]*\bchecked\b""").containsMatchIn(page), "off by default")
			assertFalse(isMature())

			val on = author.postMature("mature=true")
			assertEquals(HttpStatusCode.OK, on.status)
			assertTrue(isMature())
			assertTrue(Regex("""id="mature-warning-input"[^>]*\bchecked\b""").containsMatchIn(on.page()))
			assertTrue(isWarning(client().get(storyPath()).page()))

			val off = author.postMature("")
			assertEquals(HttpStatusCode.OK, off.status)
			assertFalse(isMature())
			assertFalse(isWarning(client().get(storyPath()).page()))
		}
	}

	@Test
	fun `nobody but the author can change the warning`(): Unit = runBlocking {
		doStartServer()
		seedStory()
		grantAccess(password = null)
		seedWhitelistedAccount(otherEmail, password)
		seedWhitelistedAccount(coAuthorEmail, password)
		database().serverDatabase.projectMemberQueries.insertMember(projectRowId(), userId(coAuthorEmail))
		setMature()

		login(otherEmail, password).use { other ->
			assertEquals(HttpStatusCode.NotFound, other.postMature("").status)
		}
		login(coAuthorEmail, password).use { coAuthor ->
			assertEquals(HttpStatusCode.NotFound, coAuthor.postMature("").status)
		}
		assertTrue(isMature())

		// Without a session the route is not reachable at all.
		val anonymous = noRedirects().use { it.postMature("") }
		assertNotEquals(HttpStatusCode.OK, anonymous.status)
		assertTrue(isMature())
	}
}
