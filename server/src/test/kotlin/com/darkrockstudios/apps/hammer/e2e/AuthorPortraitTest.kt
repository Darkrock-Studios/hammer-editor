package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.EncryptionConfig
import com.darkrockstudios.apps.hammer.EncryptionMode
import com.darkrockstudios.apps.hammer.ServerConfig
import com.darkrockstudios.apps.hammer.account.PortraitImage
import com.darkrockstudios.apps.hammer.e2e.util.WebEndToEndTest
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An author sets a portrait on the dashboard; it then stands in for the pen-name initial in their
 * avatar, and anyone can load it from the avatar's link. Driven over a real engine, through the login
 * form.
 */
class AuthorPortraitTest : WebEndToEndTest() {

	override val serverConfig = ServerConfig(
		encryption = EncryptionConfig(EncryptionMode.AES),
		communityEnabled = true,
	)

	private val email = "author@test.com"
	private val password = "password123!@#"

	private fun jpeg(width: Int = 200, height: Int = 300): ByteArray {
		val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
		image.createGraphics().apply { color = Color.ORANGE; fillRect(0, 0, width, height); dispose() }
		return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
	}

	private suspend fun HttpClient.uploadPortrait(bytes: ByteArray, htmx: Boolean = true): HttpResponse =
		submitFormWithBinaryData(
			url = route("dashboard/portrait"),
			formData = formData {
				append("portrait", bytes, Headers.build {
					append(HttpHeaders.ContentType, "image/jpeg")
					append(HttpHeaders.ContentDisposition, "filename=\"portrait.jpg\"")
				})
			},
		) {
			if (htmx) header("HX-Request", "true")
		}

	private fun accountId() = database().serverDatabase.accountQueries.findAccount(email).executeAsOne().id

	private fun storedPortrait() = database().serverDatabase.accountPortraitQueries
		.getByUserId(accountId())
		.executeAsOneOrNull()

	private fun joinCommunity() =
		database().serverDatabase.accountQueries.updateCommunityMember(community_member = true, id = accountId())

	private val portraitLink = Regex("""/a/Test-Author/portrait\?v=\d+""")

	// The template escapes "=" in attributes as "&#61;", which a browser reads back as "=".
	private fun String.decodedAttributes(): String = replace("&#61;", "=")

	private suspend fun authorPage(): String = client().get(route("a/Test-Author")).bodyAsText().decodedAttributes()

	private suspend fun portraitPath(): String = assertNotNull(portraitLink.find(authorPage())).value.removePrefix("/")

	@Test
	fun `a portrait uploaded on the dashboard replaces the initial in the author's avatar`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg())

		assertEquals(HttpStatusCode.OK, upload.status)
		assertContains(upload.bodyAsText(), "toast-success")
		val page = authorPage()
		assertContains(page, """<img class="author-avatar__image" src="${portraitLink.find(page)?.value}" alt="Portrait of Test Author">""")
		assertFalse(page.contains("avatar-letter"))

		val image = client().get(route(portraitPath()))
		assertEquals(HttpStatusCode.OK, image.status)
		assertEquals(ContentType.Image.JPEG, image.contentType()?.withoutParameters())
		val decoded = ImageIO.read(ByteArrayInputStream(image.readRawBytes()))
		assertEquals(200 to 300, decoded.width to decoded.height)
	}

	@Test
	fun `the portrait is shown once, in the avatar, not again beside the bio`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		database().serverDatabase.accountQueries.updateBio("A short bio.", accountId())
		login(email, password).uploadPortrait(jpeg())

		val page = authorPage()

		assertContains(page, "A short bio.")
		assertEquals(1, portraitLink.findAll(page).count())
	}

	@Test
	fun `an author without a portrait keeps the initial, and has no portrait link`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")

		val page = authorPage()

		assertContains(page, """<span class="avatar-letter">T</span>""")
		assertFalse(page.contains("author-avatar__image"))
		assertEquals(HttpStatusCode.NotFound, client().get(route("a/Test-Author/portrait")).status)
	}

	@Test
	fun `the authors directory shows a community author's portrait in their card`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		joinCommunity()
		login(email, password).uploadPortrait(jpeg())

		val directory = client().get(route("community/authors")).bodyAsText().decodedAttributes()

		val link = assertNotNull(portraitLink.find(directory)).value
		assertContains(directory, """<img class="author-card__portrait" src="$link" alt="" loading="lazy">""")
		assertFalse(directory.contains("author-card__initial"))
	}

	@Test
	fun `the portrait is revalidated on every use and answered 304 while unchanged`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		login(email, password).uploadPortrait(jpeg())
		val path = portraitPath()

		val first = client().get(route(path))
		val etag = assertNotNull(first.headers[HttpHeaders.ETag])
		assertEquals("private, no-cache", first.headers[HttpHeaders.CacheControl])

		val again = client().get(route(path)) { header(HttpHeaders.IfNoneMatch, etag) }

		assertEquals(HttpStatusCode.NotModified, again.status)
		assertEquals(0, again.readRawBytes().size)
	}

	@Test
	fun `a replaced portrait no longer matches the old validator`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)
		authed.uploadPortrait(jpeg())
		val path = portraitPath()
		val etag = assertNotNull(client().get(route(path)).headers[HttpHeaders.ETag])

		authed.uploadPortrait(jpeg(width = 100, height = 100))
		val after = client().get(route(path)) { header(HttpHeaders.IfNoneMatch, etag) }

		assertEquals(HttpStatusCode.OK, after.status)
		assertEquals(100, ImageIO.read(ByteArrayInputStream(after.readRawBytes())).width)
	}

	@Test
	fun `the portrait of an author outside the community is kept out of search engines`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		login(email, password).uploadPortrait(jpeg())
		val path = portraitPath()

		val outside = client().get(route(path))
		joinCommunity()
		val member = client().get(route(path))

		assertEquals("noindex, nofollow", outside.headers["X-Robots-Tag"])
		assertNull(member.headers["X-Robots-Tag"])
	}

	@Test
	fun `removing the portrait brings back the initial`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)
		authed.uploadPortrait(jpeg())

		val removed = authed.delete(route("dashboard/portrait")) { header("HX-Request", "true") }

		assertEquals(HttpStatusCode.OK, removed.status)
		assertNull(storedPortrait())
		assertContains(authorPage(), "avatar-letter")
		assertEquals(HttpStatusCode.NotFound, client().get(route("a/Test-Author/portrait")).status)
	}

	@Test
	fun `a portrait needs a pen name, as a bio does`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password)
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg())

		assertEquals(HttpStatusCode.BadRequest, upload.status)
		assertContains(upload.bodyAsText(), "set a pen name")
		assertNull(storedPortrait())
	}

	@Test
	fun `a file that is not a portrait is refused and nothing is stored`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait("<svg onload=alert(1)>".toByteArray())

		assertContains(upload.bodyAsText(), "toast-error")
		assertContains(upload.bodyAsText(), "JPEG or PNG")
		assertNull(storedPortrait())
	}

	@Test
	fun `a damaged JPEG is reported as unreadable, not as the wrong kind of file`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg().copyOfRange(0, 200))

		val body = upload.bodyAsText()
		assertContains(body, "could not be read")
		assertFalse(body.contains("JPEG or PNG"))
		assertNull(storedPortrait())
	}

	@Test
	fun `an upload over the size limit is refused and nothing is stored`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg() + ByteArray(PortraitImage.MAX_BYTES))

		assertContains(upload.bodyAsText(), "too large")
		assertNull(storedPortrait())
	}

	@Test
	fun `a far larger upload is refused by its declared size before it is read`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg() + ByteArray(10 * 1024 * 1024))

		assertContains(upload.bodyAsText(), "too large")
		assertNull(storedPortrait())
	}

	@Test
	fun `a broken multipart body is not reported as too large`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.post(route("dashboard/portrait")) {
			header("HX-Request", "true")
			contentType(ContentType.MultiPart.FormData.withParameter("boundary", "edge"))
			// Part headers that never end.
			setBody("--edge\r\nContent-Disposition: form-data; name=\"portrait\"; filename=\"a.jpg\"")
		}

		val body = upload.bodyAsText()
		assertEquals(HttpStatusCode.BadRequest, upload.status)
		assertContains(body, "did not come through")
		assertFalse(body.contains("too large"))
		assertNull(storedPortrait())
	}

	@Test
	fun `a portrait upload without the htmx header is not accepted`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg(), htmx = false)

		assertNotEquals(HttpStatusCode.OK, upload.status)
		assertNull(storedPortrait())
	}

	@Test
	fun `the account tab shows the author their own portrait`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)
		authed.uploadPortrait(jpeg())

		val dashboard = authed.get(route("dashboard/account")).bodyAsText().decodedAttributes()
		val thumbnail = assertNotNull(Regex("""/dashboard/portrait\?v=\d+""").find(dashboard)).value

		val own = authed.get(route(thumbnail.removePrefix("/")))
		assertEquals(ContentType.Image.JPEG, own.contentType()?.withoutParameters())
		assertTrue(own.headers[HttpHeaders.CacheControl].orEmpty().contains("no-cache"))
		// Someone not signed in is sent to the login page, not given the image.
		val stranger = client().get(route(thumbnail.removePrefix("/")))
		assertNotEquals(ContentType.Image.JPEG, stranger.contentType()?.withoutParameters())
	}
}
