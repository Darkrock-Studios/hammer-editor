package com.darkrockstudios.apps.hammer.common.compose.markdown

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.common.compose.ApplySmartPunctuation
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.LocalSmartPunctuation
import com.darkrockstudios.texteditor.RichTextStyles
import com.darkrockstudios.texteditor.TextEditorStyle
import com.darkrockstudios.texteditor.markdown.MarkdownConfiguration
import com.darkrockstudios.texteditor.markdown.MarkdownExtension
import com.darkrockstudios.texteditor.markdown.ParagraphSeparator
import com.darkrockstudios.texteditor.markdown.withMarkdown
import com.darkrockstudios.texteditor.rememberTextEditorStyle
import com.darkrockstudios.texteditor.richstyle.ImageBlockSize
import com.darkrockstudios.texteditor.richstyle.ImageLength
import com.darkrockstudios.texteditor.state.TextEditorState

/**
 * One editor line per markdown line. The library default, BLANK_LINE, drops the blank lines
 * between paragraphs on import and rewrites single-newline paragraphs on export.
 */
val HammerMarkdownConfiguration = MarkdownConfiguration(paragraphSeparator = ParagraphSeparator.NEWLINE)

/**
 * Every embedded image is drawn at the same share of the editor's width, scaled up or down to it
 * with its aspect ratio kept, so a page of mixed photographs reads evenly and a tall one leaves
 * room for the text around it.
 */
val HammerImageBlockSize = ImageBlockSize(maxWidth = ImageLength.Fraction(0.7f), upscale = true)

/** The side of the square frame a card draws each of its images in. */
val CardImageFrame: Dp = 160.dp

/**
 * A card's images, each fitted inside the same [CardImageFrame] box whether it is loading, loaded or
 * failed, so a card keeps its height while its images load.
 */
val CardImageBlockSize = ImageBlockSize.Framed(
	height = ImageLength.Absolute(CardImageFrame),
	width = ImageLength.Absolute(CardImageFrame),
)

/**
 * This editor as markdown in [HammerMarkdownConfiguration], its images resolved through
 * [LocalImageProvider]. [richTextStyles] are assigned before the extension is made, and [init]
 * runs once on each new one. A new one is made for a new editor or image provider. Typed text gets
 * smart punctuation while [LocalSmartPunctuation] is on.
 */
@Composable
fun TextEditorState.rememberHammerMarkdown(
	richTextStyles: RichTextStyles,
	init: MarkdownExtension.() -> Unit = {},
): MarkdownExtension {
	val imageProvider = LocalImageProvider.current
	ApplySmartPunctuation(this)
	return remember(this, imageProvider) {
		this.richTextStyles = richTextStyles
		withMarkdown(HammerMarkdownConfiguration, imageProvider).apply(init)
	}
}

/** [rememberTextEditorStyle] with images drawn at [imageSize], [HammerImageBlockSize] by default. */
@Composable
fun rememberHammerEditorStyle(
	textStyle: TextStyle,
	focusedBorderColor: Color = MaterialTheme.colorScheme.outline,
	unfocusedBorderColor: Color = MaterialTheme.colorScheme.outlineVariant,
	imageSize: ImageBlockSize = HammerImageBlockSize,
): TextEditorStyle = rememberTextEditorStyle(
	textStyle = textStyle,
	focusedBorderColor = focusedBorderColor,
	unfocusedBorderColor = unfocusedBorderColor,
	imageSize = imageSize,
)
