import coil3.ImageLoader
import coil3.PlatformContext
import coil3.memory.MemoryCache
import com.darkrockstudios.apps.hammer.common.compose.images.CoilImageBitmapLoader
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CoilImageBitmapLoaderTest {

	@TempDir
	lateinit var dir: File

	private val context = PlatformContext.INSTANCE
	private val imageLoader = ImageLoader.Builder(context)
		.memoryCache { MemoryCache.Builder().maxSizeBytes(64 * 1024 * 1024).build() }
		.build()

	private fun writePng(width: Int, height: Int): String {
		val surface = Surface.makeRasterN32Premul(width, height)
		val png = surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
		return File(dir, "image.png").apply { writeBytes(png) }.absolutePath
	}

	@Test
	fun `a small decode is not served the large decode of the same file`() = runTest {
		val path = writePng(1000, 500)
		val editor = CoilImageBitmapLoader(imageLoader, context)
		val card = CoilImageBitmapLoader(imageLoader, context, maxSize = 160)

		val large = editor.load(path, "v1")!!
		val small = card.load(path, "v1")!!

		assertEquals(1000, large.width)
		assertTrue(small.width < 1000, "card decode is ${small.width} px wide")
	}

	@Test
	fun `a decode of each size is reused from the memory cache`() = runTest {
		val path = writePng(1000, 500)
		val editor = CoilImageBitmapLoader(imageLoader, context)
		val card = CoilImageBitmapLoader(imageLoader, context, maxSize = 160)

		val large = editor.load(path, "v1")!!
		val small = card.load(path, "v1")!!
		File(path).delete()

		assertEquals(large.width, editor.load(path, "v1")!!.width)
		assertEquals(small.width, card.load(path, "v1")!!.width)
	}
}
