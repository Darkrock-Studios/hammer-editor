package com.darkrockstudios.apps.hammer.common.data.references

/**
 * How an image embedded in text is laid out: drawn at [widthPercent] of the text width (null: the
 * default size), and floated to one side with the text wrapping around it, or centred when [float]
 * is null. Stored on the image's source; see [ImageReferenceSyntax.reference].
 */
data class ImageLayout(
	val widthPercent: Int? = null,
	val float: ImageFloat? = null,
) {
	companion object {
		val DEFAULT = ImageLayout()
	}
}

/** The side of the text an image floats to. */
enum class ImageFloat {
	LEFT,
	RIGHT,
}
