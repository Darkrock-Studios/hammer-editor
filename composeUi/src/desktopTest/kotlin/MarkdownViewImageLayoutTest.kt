import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.MarkdownView
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.texteditor.richstyle.ImageBlockResource
import com.darkrockstudios.texteditor.richstyle.ImageProvider
import org.junit.Rule
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.test.assertTrue

/** A read-only view, such as reader mode, draws an image's layout only when asked to. */
class MarkdownViewImageLayoutTest {

	@get:Rule
	val compose = createComposeRule()

	private val blue = ImageBlockResource.Loaded(
		BufferedImage(200, 100, BufferedImage.TYPE_INT_ARGB).apply {
			createGraphics().apply { color = Color.BLUE; fillRect(0, 0, 200, 100); dispose() }
		}.toComposeImageBitmap()
	)

	private val images = object : ImageProvider {
		override fun resolve(source: String): State<ImageBlockResource> =
			mutableStateOf(if (ImageReferenceSyntax.parseId(source) == 3) blue else ImageBlockResource.Failed("missing"))
	}

	/** The first and last columns drawn blue, and the view's width, in pixels. */
	private fun show(markdown: String, imageLayouts: Boolean): Triple<Int, Int, Int> {
		compose.setContent {
			KoinApplicationPreview {
				CompositionLocalProvider(LocalImageProvider provides images) {
					MarkdownView(
						markdown = markdown,
						imageLayouts = imageLayouts,
						importDuringComposition = true,
						modifier = Modifier.width(400.dp).testTag(VIEW_TAG),
					)
				}
			}
		}
		compose.waitForIdle()
		val pixels = compose.onNodeWithTag(VIEW_TAG).captureToImage().toPixelMap()
		val columns = (0 until pixels.width).filter { x -> (0 until pixels.height).any { y -> pixels.isBlue(x, y) } }
		return Triple(columns.first(), columns.last(), pixels.width)
	}

	private fun PixelMap.isBlue(x: Int, y: Int) = this[x, y].let { it.blue > 0.8f && it.red < 0.2f && it.green < 0.2f }

	@Test
	fun `an image aligned right is drawn against the right edge`() {
		val (first, last, width) = show("Above\n![a](hammer://image/3?w=50&align=right)\nBelow", imageLayouts = true)

		assertTrue(last >= width - 2, "drawn up to $last of $width")
		assertTrue(first >= width / 2 - 2, "drawn from $first of $width")
	}

	@Test
	fun `an image aligned left is drawn against the left edge`() {
		val (first, last, width) = show("Above\n![a](hammer://image/3?w=50&align=left)\nBelow", imageLayouts = true)

		assertTrue(first <= 1, "drawn from $first of $width")
		assertTrue(last <= width / 2 + 1, "drawn up to $last of $width")
	}

	@Test
	fun `a view not asked for layouts centres the image`() {
		val (first, last, width) = show("Above\n![a](hammer://image/3?w=50&align=right)\nBelow", imageLayouts = false)

		assertTrue(first > 1 && last < width - 2, "drawn from $first to $last of $width")
	}

	private companion object {
		const val VIEW_TAG = "markdown-view"
	}
}
