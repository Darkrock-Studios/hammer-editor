package com.darkrockstudios.apps.hammer.account

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Turns an uploaded author portrait into one that is safe to store and serve. Only JPEG and PNG are
 * accepted, recognised by their signature rather than a claimed type. The picture is decoded (only
 * every nth pixel of a large one), turned upright when a JPEG's EXIF orientation says so, scaled down
 * to fit [MAX_SIDE] square, and encoded afresh, so nothing that was in the file besides the pixels
 * (metadata, comments, anything appended) survives.
 */
object PortraitImage {
	const val MAX_BYTES = 8 * 1024 * 1024
	const val MAX_SIDE = 2000
	const val MAX_MEGAPIXELS = 50
	// The decoder holds whole source rows before subsampling, so a long side bounds memory as the pixel count can't.
	const val MAX_SOURCE_SIDE = 20_000

	// Checked against the header before decoding: a small file can declare a picture far too large to hold.
	private const val MAX_PIXELS = MAX_MEGAPIXELS * 1_000_000L
	// Decoded no larger than this on the long side, so the raster stays small whatever the file declares.
	// Twice MAX_SIDE leaves the final scale real pixels to smooth over.
	private const val MAX_DECODED_SIDE = 2 * MAX_SIDE
	private const val JPEG_QUALITY = 0.9f

	sealed interface Result {
		class Accepted(val bytes: ByteArray, val contentType: String) : Result
		/** Not a JPEG or PNG. */
		data object NotSupported : Result
		/** A JPEG or PNG by its signature, but not one that could be decoded. */
		data object Unreadable : Result
		data object TooLarge : Result
		data object TooManyPixels : Result
		data object TooLong : Result
	}

	internal enum class Format(val imageIoName: String, val contentType: String) {
		JPEG("jpeg", "image/jpeg"),
		PNG("png", "image/png"),
	}

	internal sealed interface Decoded {
		class Picture(val image: BufferedImage, val format: Format) : Decoded
		class Refused(val result: Result) : Decoded
	}

	fun process(bytes: ByteArray): Result {
		if (bytes.size > MAX_BYTES) return Result.TooLarge
		val picture = when (val decoded = decode(bytes)) {
			is Decoded.Refused -> return decoded.result
			is Decoded.Picture -> decoded
		}
		val scaled = scaledToFit(picture.image)
		val upright = if (picture.format == Format.JPEG) upright(scaled, ExifOrientation.read(bytes)) else scaled
		return Result.Accepted(encode(upright, picture.format), picture.format.contentType)
	}

	private fun formatOf(bytes: ByteArray): Format? = when {
		bytes.startsWith(JPEG_SIGNATURE) -> Format.JPEG
		bytes.startsWith(PNG_SIGNATURE) -> Format.PNG
		else -> null
	}

	internal fun decode(bytes: ByteArray): Decoded {
		val format = formatOf(bytes) ?: return Decoded.Refused(Result.NotSupported)
		val reader = ImageIO.getImageReadersByFormatName(format.imageIoName).next()
		return try {
			ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { input ->
				// Reading metadata would inflate every PNG zTXt/iTXt chunk and keep the text, unbounded in total.
				// EXIF orientation comes from ExifOrientation, not from here.
				reader.setInput(input, false, true)
				val width = reader.getWidth(0)
				val height = reader.getHeight(0)
				when {
					width <= 0 || height <= 0 -> Decoded.Refused(Result.Unreadable)
					width.toLong() * height > MAX_PIXELS -> Decoded.Refused(Result.TooManyPixels)
					max(width, height) > MAX_SOURCE_SIDE -> Decoded.Refused(Result.TooLong)
					else -> {
						val step = subsamplingStep(max(width, height))
						val param = reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) }
						Decoded.Picture(reader.read(0, param), format)
					}
				}
			}
		} catch (_: IOException) {
			Decoded.Refused(Result.Unreadable)
		} catch (_: RuntimeException) {
			// ImageIO's decoders throw assorted runtime exceptions on malformed input.
			Decoded.Refused(Result.Unreadable)
		} finally {
			reader.dispose()
		}
	}

	private fun subsamplingStep(longest: Int): Int = (longest + MAX_DECODED_SIDE - 1) / MAX_DECODED_SIDE

	private fun scaledToFit(image: BufferedImage): BufferedImage {
		val longest = max(image.width, image.height)
		if (longest <= MAX_SIDE) return image
		val scale = MAX_SIDE.toDouble() / longest
		val width = (image.width * scale).roundToInt().coerceAtLeast(1)
		val height = (image.height * scale).roundToInt().coerceAtLeast(1)
		return BufferedImage(width, height, typeFor(image)).also { scaled ->
			scaled.createGraphics().apply {
				setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
				setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
				drawImage(image, 0, 0, width, height, null)
				dispose()
			}
		}
	}

	/**
	 * Applies an EXIF orientation (1 to 8), which the re-encoded file no longer carries. Cameras save the
	 * sensor's pixels as they are and record how to turn them; browsers apply that, so without it a phone
	 * photo would come out on its side.
	 */
	internal fun upright(image: BufferedImage, orientation: Int): BufferedImage {
		if (orientation !in 2..8) return image
		val w = image.width
		val h = image.height
		val swapsSides = orientation >= 5
		val outW = if (swapsSides) h else w
		val outH = if (swapsSides) w else h
		val source = inSrgb(image).getRGB(0, 0, w, h, null, 0, w)
		val target = IntArray(source.size)
		for (y in 0 until h) {
			for (x in 0 until w) {
				val (tx, ty) = when (orientation) {
					2 -> (w - 1 - x) to y
					3 -> (w - 1 - x) to (h - 1 - y)
					4 -> x to (h - 1 - y)
					5 -> y to x
					6 -> (h - 1 - y) to x
					7 -> (h - 1 - y) to (w - 1 - x)
					else -> y to (w - 1 - x)
				}
				target[ty * outW + tx] = source[y * w + x]
			}
		}
		return BufferedImage(outW, outH, typeFor(image)).also { it.setRGB(0, 0, outW, outH, target, 0, outW) }
	}

	// getRGB on a decoded greyscale JPEG converts its linear grey to sRGB and lightens it; drawImage copies the level.
	private fun inSrgb(image: BufferedImage): BufferedImage {
		if (image.colorModel.colorSpace.isCS_sRGB) return image
		return BufferedImage(image.width, image.height, typeFor(image)).also { rgb ->
			rgb.createGraphics().apply { drawImage(image, 0, 0, null); dispose() }
		}
	}

	private fun typeFor(image: BufferedImage): Int =
		if (image.colorModel.hasAlpha()) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB

	private fun encode(image: BufferedImage, format: Format): ByteArray {
		val out = ByteArrayOutputStream()
		when (format) {
			Format.PNG -> ImageIO.write(image, "png", out)
			Format.JPEG -> {
				val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
				val param = writer.defaultWriteParam.apply {
					compressionMode = ImageWriteParam.MODE_EXPLICIT
					compressionQuality = JPEG_QUALITY
				}
				try {
					ImageIO.createImageOutputStream(out).use { stream ->
						writer.output = stream
						writer.write(null, IIOImage(withoutAlpha(image), null, null), param)
					}
				} finally {
					writer.dispose()
				}
			}
		}
		return out.toByteArray()
	}

	// JPEG has no alpha channel, and a decoded JPEG can come back in a colour layout the writer won't take.
	private fun withoutAlpha(image: BufferedImage): BufferedImage {
		if (image.type == BufferedImage.TYPE_INT_RGB || image.type == BufferedImage.TYPE_3BYTE_BGR) return image
		return BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB).also { rgb ->
			rgb.createGraphics().apply { drawImage(image, 0, 0, null); dispose() }
		}
	}

	private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
		size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

	private val JPEG_SIGNATURE = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
	private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
}

/** Reads the orientation tag from a JPEG's EXIF block. Anything missing or malformed reads as 1, upright. */
internal object ExifOrientation {
	private const val UPRIGHT = 1
	private const val ORIENTATION_TAG = 0x0112
	private const val APP1 = 0xE1
	private const val START_OF_SCAN = 0xDA
	private val EXIF_HEADER = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

	fun read(jpeg: ByteArray): Int {
		var pos = 2 // past the start-of-image marker
		while (pos + 4 <= jpeg.size) {
			if (jpeg.u8(pos) != 0xFF) return UPRIGHT
			val marker = jpeg.u8(pos + 1)
			if (marker == START_OF_SCAN) return UPRIGHT
			val length = jpeg.u16(pos + 2, bigEndian = true)
			if (length < 2) return UPRIGHT
			val body = pos + 4
			val end = pos + 2 + length
			if (end > jpeg.size) return UPRIGHT
			if (marker == APP1 && hasExifHeader(jpeg, body, end)) {
				return fromTiff(jpeg, body + EXIF_HEADER.size, end)
			}
			pos = end
		}
		return UPRIGHT
	}

	private fun hasExifHeader(bytes: ByteArray, start: Int, end: Int): Boolean =
		end - start >= EXIF_HEADER.size && EXIF_HEADER.indices.all { bytes[start + it] == EXIF_HEADER[it] }

	// A TIFF header (byte order, 42, offset of the first directory), then that directory's 12-byte entries.
	private fun fromTiff(bytes: ByteArray, tiff: Int, end: Int): Int {
		if (tiff + 8 > end) return UPRIGHT
		val bigEndian = when (String(bytes, tiff, 2, Charsets.ISO_8859_1)) {
			"MM" -> true
			"II" -> false
			else -> return UPRIGHT
		}
		if (bytes.u16(tiff + 2, bigEndian) != 42) return UPRIGHT
		val offset = bytes.u32(tiff + 4, bigEndian)
		if (offset > end - tiff - 2) return UPRIGHT
		val directory = tiff + offset.toInt()
		val entries = bytes.u16(directory, bigEndian)
		for (i in 0 until entries) {
			val entry = directory + 2 + i * 12
			if (entry + 12 > end) return UPRIGHT
			if (bytes.u16(entry, bigEndian) == ORIENTATION_TAG) {
				val value = bytes.u16(entry + 8, bigEndian)
				return if (value in 1..8) value else UPRIGHT
			}
		}
		return UPRIGHT
	}

	private fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF

	private fun ByteArray.u16(at: Int, bigEndian: Boolean): Int =
		if (bigEndian) (u8(at) shl 8) or u8(at + 1) else u8(at) or (u8(at + 1) shl 8)

	private fun ByteArray.u32(at: Int, bigEndian: Boolean): Long {
		val high = u16(if (bigEndian) at else at + 2, bigEndian).toLong()
		val low = u16(if (bigEndian) at + 2 else at, bigEndian).toLong()
		return (high shl 16) or low
	}
}
