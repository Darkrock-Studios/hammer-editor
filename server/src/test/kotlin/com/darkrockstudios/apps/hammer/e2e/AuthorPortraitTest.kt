package com.darkrockstudios.apps.hammer.e2e

import com.darkrockstudios.apps.hammer.account.PortraitImage
import com.darkrockstudios.apps.hammer.e2e.util.WebEndToEndTest
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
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

/**
 * An author sets a portrait on the dashboard; their author page shows it beside the bio, and anyone
 * can load it from the page's link. Driven over a real engine, through the login form.
 */
class AuthorPortraitTest : WebEndToEndTest() {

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

	private fun storedPortrait() = database().serverDatabase.accountPortraitQueries
		.getByUserId(database().serverDatabase.accountQueries.findAccount(email).executeAsOne().id)
		.executeAsOneOrNull()

	private val portraitLink = Regex("""/a/Test-Author/portrait\?v=\d+""")

	// The template escapes "=" in attributes as "&#61;", which a browser reads back as "=".
	private fun String.decodedAttributes(): String = replace("&#61;", "=")

	private suspend fun authorPage(): String = client().get(route("a/Test-Author")).bodyAsText().decodedAttributes()

	@Test
	fun `a portrait uploaded on the dashboard is shown on the author page`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg())

		assertEquals(HttpStatusCode.OK, upload.status)
		assertContains(upload.bodyAsText(), "toast-success")
		val page = authorPage()
		assertContains(page, "author-portrait")
		val link = assertNotNull(portraitLink.find(page)).value

		val image = client().get(route(link.removePrefix("/")))
		assertEquals(HttpStatusCode.OK, image.status)
		assertEquals(ContentType.Image.JPEG, image.contentType()?.withoutParameters())
		val decoded = ImageIO.read(ByteArrayInputStream(image.readRawBytes()))
		assertEquals(200 to 300, decoded.width to decoded.height)
	}

	@Test
	fun `an author with a portrait but no bio still has it shown`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		check(database().serverDatabase.accountQueries.findAccount(email).executeAsOne().bio.isNullOrBlank())
		login(email, password).uploadPortrait(jpeg())

		val page = authorPage()

		assertContains(page, "author-bio")
		assertNotNull(portraitLink.find(page))
	}

	@Test
	fun `an author without a portrait has none on their page, and no portrait link`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")

		assertFalse(authorPage().contains("author-portrait"))
		assertEquals(HttpStatusCode.NotFound, client().get(route("a/Test-Author/portrait")).status)
	}

	@Test
	fun `removing the portrait takes it off the author page`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)
		authed.uploadPortrait(jpeg())

		val removed = authed.delete(route("dashboard/portrait")) { header("HX-Request", "true") }

		assertEquals(HttpStatusCode.OK, removed.status)
		assertNull(storedPortrait())
		assertFalse(authorPage().contains("author-portrait"))
		assertEquals(HttpStatusCode.NotFound, client().get(route("a/Test-Author/portrait")).status)
	}

	@Test
	fun `a file that is not a portrait is refused and nothing is stored`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait("<svg onload=alert(1)>".toByteArray())

		assertContains(upload.bodyAsText(), "toast-error")
		assertNull(storedPortrait())
	}

	@Test
	fun `an upload over the size limit is refused and nothing is stored`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg() + ByteArray(PortraitImage.MAX_BYTES))

		assertContains(upload.bodyAsText(), "toast-error")
		assertNull(storedPortrait())
	}

	@Test
	fun `a far larger upload is refused by its declared size before it is read`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)

		val upload = authed.uploadPortrait(jpeg() + ByteArray(10 * 1024 * 1024))

		assertContains(upload.bodyAsText(), "toast-error")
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
	fun `the dashboard shows the author their own portrait`(): Unit = runBlocking {
		doStartServer()
		seedWhitelistedAccount(email, password, penName = "Test Author")
		val authed = login(email, password)
		authed.uploadPortrait(jpeg())

		val dashboard = authed.get(route("dashboard")).bodyAsText().decodedAttributes()
		val thumbnail = assertNotNull(Regex("""/dashboard/portrait\?v=\d+""").find(dashboard)).value

		val own = authed.get(route(thumbnail.removePrefix("/")))
		assertEquals(ContentType.Image.JPEG, own.contentType()?.withoutParameters())
		// Someone not signed in is sent to the login page, not given the image.
		val stranger = client().get(route(thumbnail.removePrefix("/")))
		assertNotEquals(ContentType.Image.JPEG, stranger.contentType()?.withoutParameters())
	}
}
