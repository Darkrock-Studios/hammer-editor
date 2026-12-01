import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.width
import com.darkrockstudios.apps.hammer.common.compose.LocalImageNames
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdMarkdownCard
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.texteditor.richstyle.ImageBlockResource
import com.darkrockstudios.texteditor.richstyle.ImageProvider
import org.junit.Rule
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.test.assertTrue

/** A note card can draw the images its note embeds; other cards name them. */
class HdMarkdownCardImageTest {

	@get:Rule
	val compose = createComposeRule()

	/** Every image is a small, solid blue picture, already loaded. */
	private object BlueImages : ImageProvider {
		private val blue = BufferedImage(40, 30, BufferedImage.TYPE_INT_ARGB).apply {
			createGraphics().apply { color = Color.BLUE; fillRect(0, 0, 40, 30); dispose() }
		}.toComposeImageBitmap()

		override fun resolve(source: String): State<ImageBlockResource> = mutableStateOf(ImageBlockResource.Loaded(blue))
	}

	private fun PixelMap.isBlue(x: Int, y: Int) = this[x, y].let { it.blue > 0.8f && it.red < 0.2f && it.green < 0.2f }

	private fun PixelMap.blueRows() = (0 until height).filter { y -> (0 until width).any { x -> isBlue(x, y) } }

	private fun showCard(showImages: Boolean) {
		compose.setContent {
			KoinApplicationPreview {
				CompositionLocalProvider(
					LocalImageProvider provides BlueImages,
					LocalImageNames provides { id -> if (id == 3) "Script" else null },
				) {
					HdMarkdownCard(
						markdown = "Above\n![Script](hammer://image/3)\nBelow",
						metaStart = "01 DEC `26",
						metaEnd = "2 W",
						onClick = {},
						showImages = showImages,
						modifier = Modifier.width(400.dp).testTag(CARD_TAG),
					)
				}
			}
		}
		compose.waitForIdle()
	}

	@Test
	fun `a card that shows images draws the picture across its width, with the text below it`() {
		showCard(showImages = true)

		val pixels = compose.onNodeWithTag(CARD_TAG).captureToImage().toPixelMap()
		val rows = pixels.blueRows()
		assertTrue(rows.isNotEmpty(), "no picture on the card")
		val widest = rows.maxOf { y -> (0 until pixels.width).count { x -> pixels.isBlue(x, y) } }
		assertTrue(widest > pixels.width / 2, "the picture is $widest px wide on a ${pixels.width} px card")
		val textBelow = (rows.last() + 1 until pixels.height).any { y ->
			(0 until pixels.width).any { x -> pixels[x, y].let { it.red < 0.4f && it.green < 0.4f && it.blue < 0.4f } }
		}
		assertTrue(textBelow, "no text below the picture")
	}

	@Test
	fun `a card that doesn't show images names them instead`() {
		showCard(showImages = false)

		val pixels = compose.onNodeWithTag(CARD_TAG).captureToImage().toPixelMap()
		assertTrue(pixels.blueRows().isEmpty(), "the picture was drawn")
		compose.onNodeWithText("Script", substring = true, useUnmergedTree = true).assertExists()
	}

	private companion object {
		const val CARD_TAG = "card"
	}
}
