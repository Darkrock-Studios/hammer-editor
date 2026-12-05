package com.darkrockstudios.apps.hammer.common.compose.markdowneditor

import com.darkrockstudios.apps.hammer.common.data.references.ImageAlign
import com.darkrockstudios.apps.hammer.common.data.references.ImageLayout
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import com.darkrockstudios.texteditor.CharLineOffset
import com.darkrockstudios.texteditor.richstyle.IMAGE_PLACEHOLDER
import com.darkrockstudios.texteditor.richstyle.ImageBlockAlignment
import com.darkrockstudios.texteditor.richstyle.ImageBlockSize
import com.darkrockstudios.texteditor.richstyle.ImageBlockSpanStyle
import com.darkrockstudios.texteditor.richstyle.ImageLength
import com.darkrockstudios.texteditor.richstyle.RichSpan
import com.darkrockstudios.texteditor.state.TextEditorState

fun ImageLayout.blockSize(): ImageBlockSize? =
	widthPercent?.let { ImageBlockSize(maxWidth = ImageLength.Fraction(it / 100f), upscale = true) }

fun ImageLayout.blockAlignment(): ImageBlockAlignment = when (align) {
	ImageAlign.LEFT -> ImageBlockAlignment.Left
	ImageAlign.RIGHT -> ImageBlockAlignment.Right
	null -> ImageBlockAlignment.Center
}

/** [this] image drawn as its source's layout asks. */
private fun ImageBlockSpanStyle.laidOut(): ImageBlockSpanStyle {
	val layout = ImageReferenceSyntax.parseLayout(source)
	return copy(size = layout.blockSize(), align = layout.blockAlignment())
}

/**
 * Draws each image as its source's layout asks. The editor's Markdown import draws every image at
 * the default size, centred, so call this after loading text. It changes only how images are drawn,
 * not the text: there is nothing to save, and nothing to undo.
 */
fun applyImageLayouts(state: TextEditorState) {
	val stale = state.richSpanManager.getAllRichSpans().filter { span ->
		val style = span.style as? ImageBlockSpanStyle ?: return@filter false
		style != style.laidOut()
	}
	if (stale.isEmpty()) return
	val laidOut = stale.map { span -> RichSpan(span.range, (span.style as ImageBlockSpanStyle).laidOut()) }
	state.updateRichSpans(stale, laidOut)
}

fun imageAtCursor(state: TextEditorState): RichSpan? = imageOnLine(state, state.cursorPosition.line)

fun imageOnLine(state: TextEditorState, line: Int): RichSpan? =
	state.richSpanManager.getAllRichSpans().firstOrNull { it.style is ImageBlockSpanStyle && it.range.start.line == line }

/**
 * Lays [image] out as [layout], as one edit: it is saved with the text, and a single undo restores
 * the image as it was. Attaching a block isn't recorded in the undo history on its own, so the old
 * placeholder is deleted (which undo restores with its block) and a new one inserted with the new
 * block, all in one edit group.
 */
fun setImageLayout(state: TextEditorState, image: RichSpan, layout: ImageLayout) {
	val style = image.style as? ImageBlockSpanStyle ?: return
	val imageId = ImageReferenceSyntax.parseId(style.source) ?: return
	val start = image.range.start
	state.editGroup {
		state.delete(image.range)
		// Deleting the placeholder leaves its block behind, collapsed to nothing.
		state.richSpanManager.getAllRichSpans()
			.filter { it.style is ImageBlockSpanStyle && it.range.start.line == start.line }
			.forEach(state::removeRichSpan)
		state.cursor.updatePosition(start)
		state.insertStringAtCursor(IMAGE_PLACEHOLDER)
		state.addRichSpan(
			start = start,
			end = CharLineOffset(start.line, start.char + IMAGE_PLACEHOLDER.length),
			style = style.copy(source = ImageReferenceSyntax.reference(imageId, layout)).laidOut(),
		)
	}
}
