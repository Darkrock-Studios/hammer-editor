package com.darkrockstudios.apps.hammer.account

import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PortraitImageTest {

	private fun encode(format: String, width: Int, height: Int): ByteArray {
		val type = if (format == "png") BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
		val image = BufferedImage(width, height, type)
		image.createGraphics().apply { color = Color.ORANGE; fillRect(0, 0, width, height); dispose() }
		return ByteArrayOutputStream().also { ImageIO.write(image, format, it) }.toByteArray()
	}

	private fun decode(bytes: ByteArray): BufferedImage = ImageIO.read(ByteArrayInputStream(bytes))

	private fun dimensions(bytes: ByteArray): Pair<Int, Int> = decode(bytes).let { it.width to it.height }

	@Test
	fun `a JPEG is accepted and re-encoded as a JPEG of the same size`() {
		val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(encode("jpg", 300, 400)))

		assertEquals("image/jpeg", result.contentType)
		assertEquals(300 to 400, dimensions(result.bytes))
	}

	@Test
	fun `a PNG is accepted and re-encoded as a PNG`() {
		val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(encode("png", 120, 80)))

		assertEquals("image/png", result.contentType)
		assertEquals(120 to 80, dimensions(result.bytes))
	}

	@Test
	fun `an image larger than the limit is scaled down to fit, keeping its shape`() {
		val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(encode("jpg", 3000, 1500)))

		assertEquals(PortraitImage.MAX_SIDE to PortraitImage.MAX_SIDE / 2, dimensions(result.bytes))
	}

	@Test
	fun `whatever rides along in the file besides the picture is dropped`() {
		val jpeg = encode("jpg", 40, 40)
		val marker = "HIDDEN-METADATA-42".toByteArray()
		// A JPEG comment segment (FF FE, then its length) right after the start-of-image marker.
		val comment = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, (marker.size + 2).toByte()) + marker
		val withComment = jpeg.copyOfRange(0, 2) + comment + jpeg.copyOfRange(2, jpeg.size)
		check(String(withComment, Charsets.ISO_8859_1).contains("HIDDEN-METADATA-42"))

		val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(withComment))

		assertFalse(String(result.bytes, Charsets.ISO_8859_1).contains("HIDDEN-METADATA-42"))
	}

	@Test
	fun `a file that is not a JPEG or PNG image is refused`() {
		assertIs<PortraitImage.Result.NotSupported>(PortraitImage.process("not an image at all".toByteArray()))
		assertIs<PortraitImage.Result.NotSupported>(PortraitImage.process(encode("gif", 20, 20)))
		assertIs<PortraitImage.Result.NotSupported>(PortraitImage.process(ByteArray(0)))
	}

	@Test
	fun `a JPEG or PNG signature followed by nothing decodable is unreadable`() {
		val brokenJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(100)
		val truncatedPng = encode("png", 50, 50).let { it.copyOfRange(0, it.size / 2) }

		assertIs<PortraitImage.Result.Unreadable>(PortraitImage.process(brokenJpeg))
		assertIs<PortraitImage.Result.Unreadable>(PortraitImage.process(truncatedPng))
	}

	@Test
	fun `a small file holding an enormous picture is refused without decoding it`() {
		val side = 12_000
		val png = blankPng(side, side)
		check(png.size < PortraitImage.MAX_BYTES) { "The test file should be small: ${png.size} bytes" }

		assertIs<PortraitImage.Result.TooManyPixels>(PortraitImage.process(png))
	}

	@Test
	fun `a picture too long on one side is refused, though its pixel count is allowed`() {
		val png = blankPng(PortraitImage.MAX_SOURCE_SIDE + 1, 1)

		assertIs<PortraitImage.Result.TooLong>(PortraitImage.process(png))
	}

	@Test
	fun `a picture at the longest allowed side is accepted`() {
		val png = blankPng(PortraitImage.MAX_SOURCE_SIDE, 2)

		assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(png))
	}

	@Test
	fun `a large picture is decoded at a fraction of its size, not in full`() {
		val png = blankPng(7000, 5000)

		val decoded = assertIs<PortraitImage.Decoded.Picture>(PortraitImage.decode(png)).image

		val longest = maxOf(decoded.width, decoded.height)
		assertTrue(longest <= 2 * PortraitImage.MAX_SIDE)
		assertTrue(longest >= PortraitImage.MAX_SIDE)
		assertEquals(7000.0 / 5000, decoded.width.toDouble() / decoded.height, 0.01)
	}

	@Test
	fun `a small file holding a large 16-bit picture is scaled to fit`() {
		// Decoded in full this would be a 7000 x 7000 raster at 8 bytes a pixel, about 390 MB.
		val png = blankPng(7000, 7000, bitDepth = 16, colorType = PNG_RGBA)
		check(png.size < PortraitImage.MAX_BYTES)

		val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(png))

		assertEquals(PortraitImage.MAX_SIDE to PortraitImage.MAX_SIDE, dimensions(result.bytes))
	}

	@Test
	fun `a subsampled JPEG still comes out upright`() {
		val wide = BufferedImage(6000, 3000, BufferedImage.TYPE_INT_RGB)
		wide.createGraphics().apply {
			color = Color.RED; fillRect(0, 0, 3000, 3000)
			color = Color.BLUE; fillRect(3000, 0, 3000, 3000)
			dispose()
		}
		val jpeg = ByteArrayOutputStream().also { ImageIO.write(wide, "jpg", it) }.toByteArray()

		val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(withSegment(jpeg, exifSegment(6))))

		val image = decode(result.bytes)
		assertEquals(PortraitImage.MAX_SIDE / 2 to PortraitImage.MAX_SIDE, image.width to image.height)
		assertTrue(image.isRedAt(500, 200))
		assertTrue(image.isBlueAt(500, 1800))
	}

	@Test
	fun `a PNG's compressed text chunks are skipped, not inflated`() {
		// Inflated, a few hundred bytes of zTXt or iTXt can each become 256 KB of retained text. A payload
		// that is not a deflate stream at all would fail the read if the reader tried.
		val notDeflate = "not a deflate stream".toByteArray()
		val zTxt = chunk("zTXt", "Comment".toByteArray() + byteArrayOf(0, 0) + notDeflate)
		val iTxt = chunk("iTXt", "Comment".toByteArray() + byteArrayOf(0, 1, 0, 0, 0) + notDeflate)

		for (colorType in listOf(PNG_GREY, PNG_PALETTE)) {
			val png = blankPng(30, 20, colorType = colorType, extraChunks = listOf(zTxt, iTxt))

			val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(png))

			assertEquals(30 to 20, dimensions(result.bytes))
		}
	}

	@Test
	fun `a file over the size limit is refused before it is decoded`() {
		assertIs<PortraitImage.Result.TooLarge>(PortraitImage.process(ByteArray(PortraitImage.MAX_BYTES + 1)))
	}

	// --- EXIF orientation ---

	/** 40 wide, 20 high: the left half red, the right half blue. */
	private fun halvesJpeg(): ByteArray {
		val image = BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB)
		image.createGraphics().apply {
			color = Color.RED; fillRect(0, 0, 20, 20)
			color = Color.BLUE; fillRect(20, 0, 20, 20)
			dispose()
		}
		return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
	}

	/** An EXIF APP1 segment holding only an orientation tag, in either byte order. */
	private fun exifSegment(orientation: Int, bigEndian: Boolean = true): ByteArray {
		val order = if (bigEndian) java.nio.ByteOrder.BIG_ENDIAN else java.nio.ByteOrder.LITTLE_ENDIAN
		val tiff = ByteBuffer.allocate(26).order(order).apply {
			put(if (bigEndian) "MM".toByteArray() else "II".toByteArray())
			putShort(42)
			putInt(8) // the first directory follows the header
			putShort(1) // one entry
			putShort(0x0112).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0)
			putInt(0) // no next directory
		}.array()
		val body = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
		val length = body.size + 2
		return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) + body
	}

	/** Puts [segment] after the JFIF header, where a camera's EXIF block sits. */
	private fun withSegment(jpeg: ByteArray, segment: ByteArray): ByteArray {
		check(jpeg[2] == 0xFF.toByte() && jpeg[3] == 0xE0.toByte()) { "Expected a JFIF header" }
		val afterJfif = 4 + (((jpeg[4].toInt() and 0xFF) shl 8) or (jpeg[5].toInt() and 0xFF))
		return jpeg.copyOfRange(0, afterJfif) + segment + jpeg.copyOfRange(afterJfif, jpeg.size)
	}

	private fun BufferedImage.isRedAt(x: Int, y: Int): Boolean = Color(getRGB(x, y)).let { it.red > 200 && it.blue < 60 }
	private fun BufferedImage.isBlueAt(x: Int, y: Int): Boolean = Color(getRGB(x, y)).let { it.blue > 200 && it.red < 60 }

	@Test
	fun `a JPEG whose EXIF says to turn it a quarter clockwise comes out upright`() {
		val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(withSegment(halvesJpeg(), exifSegment(6))))

		val image = decode(result.bytes)
		assertEquals(20 to 40, image.width to image.height)
		// Turned clockwise, the left (red) half is now on top.
		assertTrue(image.isRedAt(10, 5))
		assertTrue(image.isBlueAt(10, 35))
	}

	@Test
	fun `a little-endian EXIF block is read the same way`() {
		val jpeg = withSegment(halvesJpeg(), exifSegment(8, bigEndian = false))

		val image = decode(assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(jpeg)).bytes)

		// Turned anticlockwise, the left (red) half is now at the bottom.
		assertEquals(20 to 40, image.width to image.height)
		assertTrue(image.isBlueAt(10, 5))
		assertTrue(image.isRedAt(10, 35))
	}

	@Test
	fun `a turned greyscale JPEG keeps its grey level`() {
		val grey = 100
		val image = BufferedImage(40, 20, BufferedImage.TYPE_BYTE_GRAY)
		image.raster.apply { for (x in 0 until 40) for (y in 0 until 20) setSample(x, y, 0, grey) }
		val jpeg = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()

		val result = assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(withSegment(jpeg, exifSegment(6))))

		val out = decode(result.bytes)
		assertEquals(20 to 40, out.width to out.height)
		val pixel = Color(out.getRGB(10, 20))
		for (channel in listOf(pixel.red, pixel.green, pixel.blue)) {
			assertTrue(channel in grey - 4..grey + 4)
		}
	}

	@Test
	fun `an upright or missing orientation leaves the picture as it is`() {
		for (jpeg in listOf(halvesJpeg(), withSegment(halvesJpeg(), exifSegment(1)))) {
			val image = decode(assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(jpeg)).bytes)
			assertEquals(40 to 20, image.width to image.height)
			assertTrue(image.isRedAt(5, 10))
		}
	}

	@Test
	fun `a malformed EXIF block is ignored`() {
		val truncated = exifSegment(6).copyOfRange(0, 16).also {
			// Keep the declared length in step with what's left.
			it[2] = 0; it[3] = (it.size - 2).toByte()
		}
		val badOffset = exifSegment(6).also { it[4 + 6 + 4] = 0x7F } // directory offset far past the end

		for (segment in listOf(truncated, badOffset)) {
			val image = decode(assertIs<PortraitImage.Result.Accepted>(PortraitImage.process(withSegment(halvesJpeg(), segment))).bytes)
			assertEquals(40 to 20, image.width to image.height)
		}
	}

	@Test
	fun `every EXIF orientation puts the image's top-left corner where it belongs`() {
		// A 3 x 2 image with one marked pixel at the top left.
		val source = BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, 0xFFFFFF) }
		// Where that pixel lands, and the result's size, for each orientation.
		val expected = mapOf(
			1 to Triple(0, 0, 3 to 2),
			2 to Triple(2, 0, 3 to 2),
			3 to Triple(2, 1, 3 to 2),
			4 to Triple(0, 1, 3 to 2),
			5 to Triple(0, 0, 2 to 3),
			6 to Triple(1, 0, 2 to 3),
			7 to Triple(1, 2, 2 to 3),
			8 to Triple(0, 2, 2 to 3),
		)
		for ((orientation, want) in expected) {
			val (x, y, size) = want
			val turned = PortraitImage.upright(source, orientation)
			assertEquals(size, turned.width to turned.height, "orientation $orientation")
			assertEquals(0xFFFFFF, turned.getRGB(x, y) and 0xFFFFFF, "orientation $orientation")
			val lit = (0 until turned.width).sumOf { cx -> (0 until turned.height).count { cy -> turned.getRGB(cx, cy) and 0xFFFFFF != 0 } }
			assertEquals(1, lit, "orientation $orientation")
		}
	}

	private fun chunk(type: String, data: ByteArray): ByteArray {
		val typeBytes = type.toByteArray()
		val crc = CRC32().apply { update(typeBytes); update(data) }.value.toInt()
		return ByteBuffer.allocate(4).putInt(data.size).array() + typeBytes + data +
			ByteBuffer.allocate(4).putInt(crc).array()
	}

	/**
	 * A real, decodable PNG with every sample zero, so it compresses to almost nothing. [extraChunks] go
	 * between the header and the image data.
	 */
	private fun blankPng(
		width: Int,
		height: Int,
		bitDepth: Int = 8,
		colorType: Int = PNG_GREY,
		extraChunks: List<ByteArray> = emptyList(),
	): ByteArray {
		val channels = if (colorType == PNG_RGBA) 4 else 1
		val header = ByteBuffer.allocate(13).putInt(width).putInt(height)
			.put(bitDepth.toByte()).put(colorType.toByte()).put(0).put(0).put(0).array()
		// Each row is a filter byte (0) followed by the row's samples, all zero.
		val row = ByteArray(1 + width * channels * bitDepth / 8)
		val compressed = ByteArrayOutputStream()
		DeflaterOutputStream(compressed, Deflater(Deflater.BEST_SPEED)).use { deflate -> repeat(height) { deflate.write(row) } }
		// A single black entry, which every zero index points at.
		val palette = if (colorType == PNG_PALETTE) chunk("PLTE", ByteArray(3)) else ByteArray(0)
		return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
			chunk("IHDR", header) + palette + extraChunks.fold(ByteArray(0)) { all, c -> all + c } +
			chunk("IDAT", compressed.toByteArray()) + chunk("IEND", ByteArray(0))
	}

	private companion object {
		const val PNG_GREY = 0
		const val PNG_PALETTE = 3
		const val PNG_RGBA = 6
	}
}
