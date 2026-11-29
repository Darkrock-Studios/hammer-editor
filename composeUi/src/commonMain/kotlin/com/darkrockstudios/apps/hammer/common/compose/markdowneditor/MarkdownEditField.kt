package com.darkrockstudios.apps.hammer.common.compose.markdowneditor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.common.components.images.PendingImageInsert
import com.darkrockstudios.apps.hammer.common.components.images.TextCaret
import com.darkrockstudios.apps.hammer.common.compose.LocalEditorTextStyle
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.LocalRichTextStyles
import com.darkrockstudios.apps.hammer.common.compose.markdown.rememberHammerEditorStyle
import com.darkrockstudios.apps.hammer.common.compose.markdown.rememberHammerMarkdown
import com.darkrockstudios.apps.hammer.common.compose.markdown.updateRichTextStyles
import com.darkrockstudios.apps.hammer.common.compose.rememberKoinInject
import com.darkrockstudios.apps.hammer.common.compose.withParagraphIndent
import com.darkrockstudios.apps.hammer.common.spellcheck.SpellCheckRepository
import com.darkrockstudios.apps.hammer.common.utils.toEditorSpellChecker
import com.darkrockstudios.texteditor.EditorLineLimits
import com.darkrockstudios.texteditor.spellcheck.SpellCheckingTextEditor
import com.darkrockstudios.texteditor.spellcheck.rememberSpellCheckState
import kotlinx.coroutines.flow.onSubscription

/**
 * Drop-in markdown body editor with spell-check + format bar.
 *
 * `initialMarkdown` is consumed only at first composition — to seed with new content,
 * remount the field (e.g. by gating composition on a non-null state, or by passing a
 * stable `key` to a parent `key()` block).
 */
@Composable
fun MarkdownEditField(
	initialMarkdown: String,
	onMarkdownChanged: (String) -> Unit,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	enableSpellChecking: Boolean = true,
	showFormatBar: Boolean = true,
	autoFocus: Boolean = false,
	contentPadding: PaddingValues = PaddingValues(),
	minEditorHeight: Dp = 200.dp,
	/** The format bar with highlight, task lists, and tables. */
	extendedFormatBar: Boolean = true,
	/**
	 * [EditorLineLimits.Fill] takes the height left in the column, at least [minEditorHeight]; the
	 * others grow with the text, as a field in a scrolling column must, and ignore [minEditorHeight].
	 */
	lineLimits: EditorLineLimits = EditorLineLimits.Fill,
	testTag: String? = null,
	/**
	 * Opens the gallery to pick an image to embed at the caret. Adds the format bar's insert image button and its
	 * shortcut; only offered inside a project, where images resolve.
	 */
	onPickImage: ((caret: TextCaret) -> Unit)? = null,
	/**
	 * A picked image to insert. Held by the caller, so a pick outlives this field;
	 * [onPendingImageInserted] must clear it.
	 */
	pendingImage: PendingImageInsert? = null,
	onPendingImageInserted: () -> Unit = {},
) {
	val richTextStyles = LocalRichTextStyles.current
	val imageProvider = LocalImageProvider.current

	val spellCheckRepository = rememberKoinInject<SpellCheckRepository>()
	val platformSpellChecker by spellCheckRepository.dictionaryFlow.collectAsState(initial = null)

	// rememberSpellCheckState re-scans the whole document whenever this instance changes identity.
	val editorSpellChecker = remember(platformSpellChecker) { platformSpellChecker.toEditorSpellChecker() }

	val textEditorState = rememberSpellCheckState(
		spellChecker = editorSpellChecker,
		initialText = null,
		// The repository only emits a dictionary while spell checking is globally enabled,
		// so a null checker also means "disabled" — clear decorations rather than keep checking.
		enableSpellChecking = enableSpellChecking && platformSpellChecker != null,
	)
	val markdownExtension = textEditorState.textState.rememberHammerMarkdown(richTextStyles)

	val onInsertImage: (() -> Unit)? = if (onPickImage != null && imageProvider != null) {
		{ onPickImage(textEditorState.textState.textCaret()) }
	} else {
		null
	}

	// True once the text is loaded and edits reach onMarkdownChanged; editOperations has no replay.
	var reportsEdits by remember(markdownExtension) { mutableStateOf(false) }

	LaunchedEffect(markdownExtension) {
		markdownExtension.importMarkdown(initialMarkdown)
		if (enabled) {
			textEditorState.textState.editOperations
				.onSubscription { reportsEdits = true }
				.collect {
					onMarkdownChanged(markdownExtension.exportAsMarkdown())
				}
		}
	}

	LaunchedEffect(pendingImage, reportsEdits, imageProvider) {
		if (pendingImage == null || imageProvider == null || !reportsEdits) return@LaunchedEffect
		insertPendingImage(textEditorState.textState, imageProvider, pendingImage)
		onPendingImageInserted()
	}

	LaunchedEffect(richTextStyles) {
		textEditorState.textState.updateRichTextStyles(richTextStyles)
	}

	Column(
		modifier = if (enabled) {
			modifier.markdownFormatShortcuts(markdownExtension, onInsertImage)
		} else {
			modifier
		}
	) {
		if (enabled && showFormatBar) {
			MarkdownFormatBar(
				markdownState = markdownExtension,
				extended = extendedFormatBar,
				onInsertImage = onInsertImage,
			)
		}
		SpellCheckingTextEditor(
			state = textEditorState,
			enabled = enabled,
			autoFocus = autoFocus,
			style = rememberHammerEditorStyle(textStyle = LocalEditorTextStyle.current.withParagraphIndent()),
			contentPadding = contentPadding,
			lineLimits = lineLimits,
			modifier = Modifier
				.fillMaxWidth()
				.then(if (lineLimits == EditorLineLimits.Fill) Modifier.weight(1f).heightIn(min = minEditorHeight) else Modifier)
				.then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
		)
	}
}
