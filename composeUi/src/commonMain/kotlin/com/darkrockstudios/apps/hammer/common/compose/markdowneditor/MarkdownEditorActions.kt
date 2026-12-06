package com.darkrockstudios.apps.hammer.common.compose.markdowneditor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import com.arkivanov.decompose.extensions.compose.subscribeAsState
import com.darkrockstudios.apps.hammer.common.components.images.ImageInsert
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import com.darkrockstudios.texteditor.CharLineOffset
import com.darkrockstudios.texteditor.TextEditorRange
import com.darkrockstudios.texteditor.richstyle.HR_PLACEHOLDER
import com.darkrockstudios.texteditor.richstyle.HorizontalRuleSpanStyle
import com.darkrockstudios.texteditor.richstyle.IMAGE_PLACEHOLDER
import com.darkrockstudios.texteditor.richstyle.ImageBlockSpanStyle
import com.darkrockstudios.texteditor.richstyle.ImageProvider
import com.darkrockstudios.texteditor.state.TextEditorState
import com.darkrockstudios.texteditor.state.headerLevel
import com.darkrockstudios.texteditor.state.isTableCell
import com.darkrockstudios.texteditor.state.toggleBlockquote
import com.darkrockstudios.texteditor.state.toggleBulletList
import com.darkrockstudios.texteditor.state.toggleHeader
import com.darkrockstudios.texteditor.state.toggleOrderedList
import com.darkrockstudios.texteditor.state.toggleTaskList

// A table cell holds inline text alone, and a block would break the table apart.
private fun touchesTableCell(state: TextEditorState): Boolean {
	val selection = state.selector.selection
	val touched = selection?.let { listOf(it.start.line, it.end.line) } ?: listOf(state.cursorPosition.line)
	return touched.any { state.isTableCell(it) }
}

internal fun insertHorizontalRule(state: TextEditorState) {
	if (touchesTableCell(state)) return
	state.insertNewlineAtCursor()
	val hrLine = state.cursorPosition.line
	state.insertStringAtCursor(HR_PLACEHOLDER)
	state.insertNewlineAtCursor()
	state.addRichSpan(
		start = CharLineOffset(hrLine, 0),
		end = CharLineOffset(hrLine, HR_PLACEHOLDER.length),
		style = HorizontalRuleSpanStyle,
	)
}

/**
 * Inserts the image waiting in [imageInsert] at the caret once the text is loaded ([ready]). Call it
 * after the effect that collects edits: [TextEditorState.editOperations] has no replay, so an
 * earlier insert would never reach the draft.
 */
@Composable
internal fun InsertPendingImageEffect(state: TextEditorState, imageInsert: ImageInsert, ready: Boolean = true) {
	val imageProvider = LocalImageProvider.current
	val insertState by imageInsert.state.subscribeAsState()
	val imageId = insertState.pendingImageId
	LaunchedEffect(imageId, imageProvider, ready) {
		if (imageId == null || imageProvider == null || !ready) return@LaunchedEffect
		insertImageBlock(state, imageProvider, imageId)
		imageInsert.clearPending()
	}
}

/**
 * Inserts image [imageId] as a block on its own line at the caret and leaves the caret on the line
 * below. Returns false, inserting nothing, in a table cell.
 */
internal fun insertImageBlock(state: TextEditorState, provider: ImageProvider, imageId: Int): Boolean {
	if (touchesTableCell(state)) return false
	// At the start of a line the image can take the line, pushing its text down.
	if (state.selector.selection != null || state.cursorPosition.char > 0) state.insertNewlineAtCursor()
	val imageLine = state.cursorPosition.line
	state.insertStringAtCursor(IMAGE_PLACEHOLDER)
	state.insertNewlineAtCursor()
	state.addRichSpan(
		start = CharLineOffset(imageLine, 0),
		end = CharLineOffset(imageLine, IMAGE_PLACEHOLDER.length),
		style = ImageBlockSpanStyle(
			source = ImageReferenceSyntax.reference(imageId),
			alt = ImageReferenceSyntax.PLACEHOLDER_ALT,
			provider = provider,
		),
	)
	return true
}

/**
 * Keeps an image block's line holding its placeholder alone, as export writes that line as the image
 * and nothing else: text typed onto the line moves to a line of its own beside the image, and a line
 * whose placeholder was deleted loses its image.
 */
internal fun reconcileImageBlocks(state: TextEditorState) {
	val imageSpans = state.richSpanManager.getAllRichSpans()
		.filter { it.style is ImageBlockSpanStyle }
		// Bottom up, so splitting a line never moves one still to be checked.
		.sortedByDescending { it.range.start.line }
	imageSpans.forEach { span ->
		val line = span.range.start.line
		val text = state.textLines.getOrNull(line)?.text ?: return@forEach
		if (text == IMAGE_PLACEHOLDER) return@forEach

		val placeholder = span.range.start.char.takeIf { text.getOrNull(it) == ' ' }
		if (placeholder == null) {
			state.removeRichSpan(span)
			return@forEach
		}
		val before = text.substring(0, placeholder)
		val after = text.substring(placeholder + 1)
		if (after.isNotEmpty()) {
			state.replace(
				TextEditorRange(CharLineOffset(line, placeholder + 1), CharLineOffset(line, text.length)),
				"\n$after",
			)
		}
		if (before.isNotEmpty()) {
			state.replace(TextEditorRange(CharLineOffset(line, 0), CharLineOffset(line, placeholder)), "$before\n")
		}
	}
}

// Once a user types on an HR line, the placeholder space is gone — drop the rule and
// strip the tracked placeholder so the line becomes plain text. A proper fix needs
// block-level support in the editor.
internal fun reconcileHorizontalRules(state: TextEditorState) {
	val hrSpans = state.richSpanManager.getAllRichSpans()
		.filter { it.style === HorizontalRuleSpanStyle }
	if (hrSpans.isEmpty()) return
	hrSpans.forEach { span ->
		val lineIndex = span.range.start.line
		val lineText = state.textLines.getOrNull(lineIndex)?.text ?: return@forEach
		if (lineText == HR_PLACEHOLDER) return@forEach

		val placeholderChar = span.range.start.char
		val deleteAt = if (lineText.getOrNull(placeholderChar) == ' ') {
			placeholderChar
		} else {
			lineText.indexOf(' ').takeIf { it >= 0 }
		}
		if (deleteAt != null) {
			state.delete(
				TextEditorRange(
					start = CharLineOffset(lineIndex, deleteAt),
					end = CharLineOffset(lineIndex, deleteAt + 1),
				)
			)
		}
		state.removeRichSpan(span)
	}
}

private fun selectedLines(state: TextEditorState): IntRange {
	val selection = state.selector.selection
	return if (selection != null) {
		selection.start.line..selection.end.line
	} else {
		state.cursorPosition.line..state.cursorPosition.line
	}
}

internal fun toggleBlockquote(state: TextEditorState) {
	state.toggleBlockquote(selectedLines(state))
}

internal fun toggleBulletList(state: TextEditorState) {
	state.toggleBulletList(selectedLines(state))
}

internal fun toggleOrderedList(state: TextEditorState) {
	state.toggleOrderedList(selectedLines(state))
}

internal fun toggleTaskList(state: TextEditorState) {
	state.toggleTaskList(selectedLines(state))
}

internal val HEADER_CYCLE_LEVELS = 1..3

internal fun cycleHeader(state: TextEditorState, currentLevel: Int) {
	val lines = selectedLines(state)
	if (currentLevel >= HEADER_CYCLE_LEVELS.last) {
		// toggleHeader only removes a level every line already has, so clear each line by its own
		lines.forEach { line ->
			state.headerLevel(line)?.let { state.toggleHeader(line..line, it) }
		}
	} else {
		state.toggleHeader(lines, currentLevel + 1)
	}
}
