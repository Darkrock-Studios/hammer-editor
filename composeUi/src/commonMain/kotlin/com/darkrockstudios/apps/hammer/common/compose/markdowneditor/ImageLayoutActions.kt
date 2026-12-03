package com.darkrockstudios.apps.hammer.common.compose.markdowneditor

import com.darkrockstudios.apps.hammer.common.data.references.ImageLayout
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import com.darkrockstudios.texteditor.CharLineOffset
import com.darkrockstudios.texteditor.richstyle.IMAGE_PLACEHOLDER
import com.darkrockstudios.texteditor.richstyle.ImageBlockSize
import com.darkrockstudios.texteditor.richstyle.ImageBlockSpanStyle
import com.darkrockstudios.texteditor.richstyle.ImageLength
import com.darkrockstudios.texteditor.richstyle.RichSpan
import com.darkrockstudios.texteditor.state.TextEditorState

/** The size [this] layout draws an image at in the editor, or null for the editor's default size. */
fun ImageLayout.blockSize(): ImageBlockSize? =
	widthPercent?.let { ImageBlockSize(maxWidth = ImageLength.Fraction(it / 100f), upscale = true) }

/**
 * Draws each image at the width its source's layout asks for. The editor's Markdown import gives
 * every image the default size, so call this after loading text. It changes only how images are
 * drawn, not the text: there is nothing to save, and nothing to undo.
 */
fun applyImageLayouts(state: TextEditorState) {
	val unsized = state.richSpanManager.getAllRichSpans().filter { span ->
		val style = span.style as? ImageBlockSpanStyle ?: return@filter false
		style.size != ImageReferenceSyntax.parseLayout(style.source).blockSize()
	}
	if (unsized.isEmpty()) return
	val sized = unsized.map { span ->
		val style = span.style as ImageBlockSpanStyle
		RichSpan(span.range, style.copy(size = ImageReferenceSyntax.parseLayout(style.source).blockSize()))
	}
	state.updateRichSpans(unsized, sized)
}

/** The image block on the cursor's line, or null when there is none. */
fun imageAtCursor(state: TextEditorState): RichSpan? = imageOnLine(state, state.cursorPosition.line)

/** The image block on [line], or null when there is none. */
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
			style = style.copy(source = ImageReferenceSyntax.reference(imageId, layout), size = layout.blockSize()),
		)
	}
}
