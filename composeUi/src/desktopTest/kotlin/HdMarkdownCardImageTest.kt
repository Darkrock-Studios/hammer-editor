import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.darkrockstudios.apps.hammer.common.compose.LocalImageNames
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.designsystem.CARD_TEXT_LIMIT
import com.darkrockstudios.apps.hammer.common.compose.designsystem.CardMaxHeight
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdMarkdownCard
import com.darkrockstudios.apps.hammer.common.compose.markdown.CardImageFrame
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.texteditor.richstyle.ImageBlockResource
import com.darkrockstudios.texteditor.richstyle.ImageProvider
import org.junit.Rule
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A note card draws its first images in fixed frames and stays bounded; other cards name them. */
class HdMarkdownCardImageTest {

	@get:Rule
	val compose = createComposeRule()

	/** The project's images, each failed until it is set, recording which ones were asked for. */
	private class FakeImages : ImageProvider {
		val requested = mutableSetOf<Int>()
		private val states = mutableMapOf<String, MutableState<ImageBlockResource>>()

		operator fun set(id: Int, resource: ImageBlockResource) {
			state(ImageReferenceSyntax.reference(id)).value = resource
		}

		override fun resolve(source: String): State<ImageBlockResource> {
			ImageReferenceSyntax.parseId(source)?.let(requested::add)
			return state(source)
		}

		private fun state(source: String) = states.getOrPut(source) { mutableStateOf(ImageBlockResource.Failed("missing")) }
	}

	private val images = FakeImages()
	private var imageNames by mutableStateOf<(Int) -> String?>({ id -> if (id == 3) "Script" else null })

	private fun blue(width: Int, height: Int): ImageBlockResource = ImageBlockResource.Loaded(
		BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply {
			createGraphics().apply { color = Color.BLUE; fillRect(0, 0, width, height); dispose() }
		}.toComposeImageBitmap()
	)

	private fun PixelMap.isBlue(x: Int, y: Int) = this[x, y].let { it.blue > 0.8f && it.red < 0.2f && it.green < 0.2f }

	/** The width and height of the blue area drawn, in pixels. */
	private fun PixelMap.blueSize(): Pair<Int, Int> {
		val rows = (0 until height).filter { y -> (0 until width).any { x -> isBlue(x, y) } }
		val columns = (0 until width).filter { x -> rows.any { y -> isBlue(x, y) } }
		return columns.size to rows.size
	}

	private fun ImageBitmap.pixels(): IntArray = toPixelMap().buffer

	private fun px(dp: Float) = with(compose.density) { dp.dp.toPx() }

	private fun showCard(markdown: String, showImages: Boolean = true, tags: Set<String> = emptySet()) {
		compose.setContent {
			KoinApplicationPreview {
				CompositionLocalProvider(
					LocalImageProvider provides images,
					LocalImageNames provides imageNames,
				) {
					HdMarkdownCard(
						markdown = markdown,
						metaStart = "01 DEC `26",
						metaEnd = "2 W",
						onClick = {},
						showImages = showImages,
						tags = tags,
						modifier = Modifier.width(400.dp).testTag(CARD_TAG),
						markdownModifier = Modifier.testTag(BODY_TAG),
					)
				}
			}
		}
		compose.waitForIdle()
	}

	private fun spokenText(): List<String> = compose.onNodeWithTag(BODY_TAG, useUnmergedTree = true)
		.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

	private fun capture() = compose.onNodeWithTag(CARD_TAG).captureToImage()

	@Test
	fun `a large image is scaled down to fit its square frame`() {
		images[3] = blue(800, 400)
		showCard("Above\n![Script](hammer://image/3)\nBelow")

		val (width, height) = capture().toPixelMap().blueSize()
		assertTrue(abs(width - px(CardImageFrame.value)) <= 1, "drawn $width px wide")
		assertTrue(abs(height - px(CardImageFrame.value / 2)) <= 1, "drawn $height px tall")
	}

	@Test
	fun `a small image is drawn at its own size, not enlarged`() {
		images[3] = blue(40, 30)
		showCard("Above\n![Script](hammer://image/3)\nBelow")

		assertEquals(40 to 30, capture().toPixelMap().blueSize())
	}

	@Test
	fun `the card keeps its height while an image loads`() {
		images[3] = ImageBlockResource.Loading
		showCard("Above\n![Script](hammer://image/3)\nBelow")
		val loading = compose.onNodeWithTag(CARD_TAG).getUnclippedBoundsInRoot().height

		images[3] = blue(300, 900)
		compose.waitForIdle()

		assertEquals(loading, compose.onNodeWithTag(CARD_TAG).getUnclippedBoundsInRoot().height)
	}

	@Test
	fun `only the first three images are drawn`() {
		(1..5).forEach { images[it] = blue(40, 30) }
		showCard((1..5).joinToString("\n") { "![x](hammer://image/$it)" })

		assertEquals(setOf(1, 2, 3), images.requested)
	}

	@Test
	fun `a missing image shows its name in its frame`() {
		images[3] = ImageBlockResource.Loading
		showCard("Above\n![Script](hammer://image/3)\nBelow")
		val loading = capture().pixels()

		images[3] = ImageBlockResource.Failed("missing image 3")
		compose.waitForIdle()
		val named = capture().pixels()

		imageNames = { id -> if (id == 3) "Map" else null }
		compose.waitForIdle()
		val renamed = capture().pixels()

		assertFalse(named.contentEquals(loading), "a failed image looks like one still loading")
		assertFalse(named.contentEquals(renamed), "the frame doesn't show the image's name")
	}

	@Test
	fun `a long note's card stops at its maximum height, keeping its tags`() {
		(1..3).forEach { images[it] = blue(40, 30) }
		val markdown = (1..3).joinToString("\n") { "![x](hammer://image/$it)\n" + "Some words. ".repeat(40) }
		showCard(markdown, tags = setOf("gothic"))

		compose.onNodeWithTag(CARD_TAG).assertHeightIsEqualTo(CardMaxHeight)
		compose.onNodeWithText("gothic", substring = true, ignoreCase = true).assertIsDisplayed()
	}

	@Test
	fun `a long note's preview is cut off above the card's foot`() {
		(1..3).forEach { images[it] = blue(800, 800) }
		showCard((1..3).joinToString("\n") { "![x](hammer://image/$it)" }, tags = setOf("gothic"))

		val pixels = capture().toPixelMap()
		val foot = (pixels.height - px(40f).toInt() until pixels.height)
		assertTrue(foot.none { y -> (0 until pixels.width).any { x -> pixels.isBlue(x, y) } }, "an image runs into the card's foot")
	}

	@Test
	fun `a short note's card is only as tall as its content`() {
		showCard("Just a line")

		assertTrue(compose.onNodeWithTag(CARD_TAG).getUnclippedBoundsInRoot().height < CardMaxHeight)
	}

	@Test
	fun `a long note's preview is cut`() {
		showCard("word ".repeat(1000))

		val spoken = spokenText()
		assertTrue(spoken.isNotEmpty())
		assertTrue(spoken.all { it.length <= CARD_TEXT_LIMIT }, "spoken text is ${spoken.map { it.length }} long")
		assertTrue(spoken.any { it.endsWith("…") })
	}

	@Test
	fun `a screen reader hears an image's name, not its markdown`() {
		images[3] = blue(40, 30)
		showCard("Above\n![Script](hammer://image/3)\nBelow")

		val spoken = spokenText().joinToString("\n")
		assertTrue("Script" in spoken, spoken)
		assertFalse("hammer://" in spoken, spoken)
	}

	@Test
	fun `a card that doesn't show images names them instead`() {
		images[3] = blue(40, 30)
		showCard("Above\n![Script](hammer://image/3)\nBelow", showImages = false)

		assertEquals(0 to 0, capture().toPixelMap().blueSize())
		assertTrue(images.requested.isEmpty())
		compose.onNodeWithText("Script", substring = true, useUnmergedTree = true).assertExists()
	}

	private companion object {
		const val CARD_TAG = "card"
		const val BODY_TAG = "body"
	}
}
