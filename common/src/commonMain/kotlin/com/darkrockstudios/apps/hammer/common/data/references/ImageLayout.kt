package com.darkrockstudios.apps.hammer.common.data.references

/**
 * How an image embedded in text is laid out on its line: drawn at [widthPercent] of the text width
 * (null: the default size), against the side [align] names (null: centred). Stored on the image's
 * source; see [ImageReferenceSyntax.reference].
 */
data class ImageLayout(
	val widthPercent: Int? = null,
	val align: ImageAlign? = null,
) {
	companion object {
		val DEFAULT = ImageLayout()
	}
}

/** [key] is how a source spells the side. */
enum class ImageAlign(val key: String) {
	LEFT("left"),
	RIGHT("right"),
}
