package com.darkrockstudios.apps.hammer.common.compose.markdowneditor

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.common.compose.LocalEditorTextStyle
import com.darkrockstudios.apps.hammer.common.compose.LocalRichTextStyles
import com.darkrockstudios.apps.hammer.common.compose.markdown.HammerImageBlockSize
import com.darkrockstudios.apps.hammer.common.compose.markdown.rememberHammerEditorStyle
import com.darkrockstudios.apps.hammer.common.compose.markdown.rememberHammerMarkdown
import com.darkrockstudios.apps.hammer.common.compose.withParagraphIndent
import com.darkrockstudios.texteditor.RichTextView
import com.darkrockstudios.texteditor.markdown.MarkdownExtension
import com.darkrockstudios.texteditor.richstyle.ImageBlockSize
import com.darkrockstudios.texteditor.state.rememberTextEditorState

/**
 * Read-only renderer for a markdown [String]. Wraps the library's [RichTextView] so
 * inline styling (bold, italic, headers, links, strikethrough) renders through the same
 * pipeline as the editor — no surface, no scrollbar, height wraps to content.
 *
 * [semanticsText], the raw [markdown] by default, is exposed via semantics so test matchers
 * (`onNodeWithText`, `assertTextSatisfies`) and screen readers can read it.
 *
 * [importDuringComposition] parses the first text in composition instead of a frame later,
 * so the view has its real height on the first frame. A lazy list cannot scroll past a row
 * that is still empty.
 *
 * [isSelectable] lets the user select and copy text.
 *
 * [paragraphIndent] indents each paragraph's first line, as prose is set.
 *
 * [imageSize] sizes the images the [markdown] embeds. With [imageLayouts], an image whose source
 * carries a layout is drawn as that asks instead, as the scene editor draws it.
 */
@Composable
fun MarkdownView(
	markdown: String,
	modifier: Modifier = Modifier,
	contentPadding: PaddingValues = PaddingValues(0.dp),
	importDuringComposition: Boolean = false,
	isSelectable: Boolean = false,
	paragraphIndent: Boolean = true,
	imageSize: ImageBlockSize = HammerImageBlockSize,
	imageLayouts: Boolean = false,
	semanticsText: String = markdown,
) {
	val richTextStyles = LocalRichTextStyles.current
	val state = rememberTextEditorState()
	var imported by remember(state) { mutableStateOf(if (importDuringComposition) markdown else null) }
	val markdownExtension = state.rememberHammerMarkdown(richTextStyles) {
		if (importDuringComposition) importLaidOut(markdown, imageLayouts)
	}
	LaunchedEffect(markdownExtension, markdown) {
		if (imported != markdown) {
			markdownExtension.importLaidOut(markdown, imageLayouts)
			imported = markdown
		}
	}
	val style = rememberHammerEditorStyle(
		textStyle = LocalEditorTextStyle.current.let { if (paragraphIndent) it.withParagraphIndent() else it },
		imageSize = imageSize,
	)
	val viewModifier = modifier.semantics { text = AnnotatedString(semanticsText) }
	if (!importDuringComposition) {
		RichTextView(state, viewModifier, contentPadding = contentPadding, isSelectable = isSelectable, style = style)
		return
	}
	// RichTextView lays its lines out a frame after it is first measured, so a lazy list would
	// measure the row as empty. Laying them out here gives it its real height at once.
	BoxWithConstraints(viewModifier) {
		val layoutDirection = LocalLayoutDirection.current
		val width: Float = with(LocalDensity.current) {
			constraints.maxWidth - contentPadding.calculateStartPadding(layoutDirection).toPx() -
				contentPadding.calculateEndPadding(layoutDirection).toPx()
		}
		remember(state, width) {
			if (width > 0f) state.onViewportSizeChange(Size(width, Float.MAX_VALUE / 2))
		}
		RichTextView(state, Modifier.fillMaxWidth(), contentPadding = contentPadding, isSelectable = isSelectable, style = style)
	}
}

private fun MarkdownExtension.importLaidOut(markdown: String, imageLayouts: Boolean) {
	importMarkdown(markdown)
	if (imageLayouts) applyImageLayouts(editorState)
}
