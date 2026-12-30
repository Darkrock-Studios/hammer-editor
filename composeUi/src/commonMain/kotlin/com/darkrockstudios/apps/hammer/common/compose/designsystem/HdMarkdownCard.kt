package com.darkrockstudios.apps.hammer.common.compose.designsystem

import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.common.compose.Ui
import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.MarkdownView
import com.darkrockstudios.apps.hammer.common.compose.markdowneditor.rememberMarkdownPreview
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.images.rememberCardImageProvider
import com.darkrockstudios.apps.hammer.common.compose.markdown.CardImageBlockSize
import com.darkrockstudios.apps.hammer.common.compose.markdown.CardImageFrame

/**
 * The text-blob card of a browse grid (Notes, Story Ideas): mono meta masthead over a hairline
 * rule, a markdown preview, and an optional [HdTagChip] row. Structure comes from the hairline
 * border and surface tone, never elevation.
 *
 *     ┌──────────────────────────────────┐
 *     │ 03 JUL `26              256 W    │   ← mono meta row ([metaStart] / [metaEnd])
 *     │──────────────────────────────────│
 *     │ <header slot: title, stamps>     │
 *     │ Markdown preview of the body …   │
 *     │ # gothic  # coastal              │
 *     └──────────────────────────────────┘
 *
 * [surfaceModifier], [metaStartModifier] and [markdownModifier] exist so callers can attach
 * shared-element transitions (and test tags) to the card, date label, and body without the card
 * knowing about transition scopes. [surfaceModifier] is applied after the background and border
 * so the whole painted card participates in the transition.
 *
 * [showImages] draws the first [CARD_IMAGES] image lines the [markdown] holds where they are, each in
 * a [CardImageFrame] square, and names every other image in its place; otherwise every image is named.
 * It needs the project's images ([LocalImageProvider]). Such a card is also bounded: its preview is cut
 * at [CARD_TEXT_LIMIT] characters, its tags at [CARD_TAG_LINES] rows, and the card at [CardMaxHeight],
 * the preview fading out at the cut.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HdMarkdownCard(
	markdown: String,
	metaStart: String,
	metaEnd: String,
	onClick: () -> Unit,
	modifier: Modifier = Modifier,
	surfaceModifier: Modifier = Modifier,
	metaStartModifier: Modifier = Modifier,
	markdownModifier: Modifier = Modifier,
	tags: Set<String> = emptySet(),
	activeTags: Set<String> = emptySet(),
	onTagClick: (String) -> Unit = {},
	header: (@Composable ColumnScope.() -> Unit)? = null,
	showImages: Boolean = false,
) {
	val sortedTags = remember(tags) { tags.sorted() }
	val bounded = if (showImages) Modifier.heightIn(max = CardMaxHeight) else Modifier
	// `wrapContentHeight()` is defensive — staggered grid items already give children unbounded
	// height, but this guarantees the card sizes to its content even when a sibling modifier
	// propagates a max.
	Column(
		modifier = modifier
			.fillMaxWidth()
			.wrapContentHeight()
			.then(bounded)
			.hdCard()
			.then(surfaceModifier)
			.clickable(onClick = onClick),
	) {
		val tonal = LocalHdGrouping.current.isTonal
		val maxLength = if (showImages) CARD_TEXT_LIMIT else null
		val namedPreview = rememberMarkdownPreview(markdown, maxLength)
		val previewMarkdown = if (showImages) {
			rememberMarkdownPreview(markdown, maxLength, keepImages = CARD_IMAGES)
		} else {
			namedPreview
		}

		Row(
			modifier = Modifier
				.fillMaxWidth()
				.padding(horizontal = Ui.Padding.L, vertical = Ui.Padding.M),
			verticalAlignment = Alignment.CenterVertically,
		) {
			HdMonoLabel(
				text = metaStart,
				modifier = metaStartModifier,
			)
			Spacer(modifier = Modifier.weight(1f))
			HdMonoLabel(text = metaEnd)
		}

		if (!tonal) {
			HorizontalDivider(
				thickness = Dp.Hairline,
				color = MaterialTheme.colorScheme.outlineVariant,
			)
		}

		header?.invoke(this)

		if (showImages) {
			CompositionLocalProvider(LocalImageProvider provides rememberCardImageProvider(CardImageFrame)) {
				MarkdownView(
					markdown = previewMarkdown,
					semanticsText = namedPreview,
					imageSize = CardImageBlockSize,
					modifier = Modifier
						// Takes what the bounded card has left once its other rows are measured.
						.weight(1f, fill = false)
						.fillMaxWidth()
						.padding(
							horizontal = Ui.Padding.XL,
							vertical = Ui.Padding.L,
						)
						.then(markdownModifier)
						.fadeOverflow(),
				)
			}
		} else {
			MarkdownView(
				markdown = previewMarkdown,
				modifier = Modifier
					.fillMaxWidth()
					.padding(
						horizontal = Ui.Padding.XL,
						vertical = Ui.Padding.L,
					)
					.then(markdownModifier),
			)
		}

		if (tags.isNotEmpty()) {
			FlowRow(
				modifier = Modifier
					.fillMaxWidth()
					.padding(
						start = Ui.Padding.L,
						end = Ui.Padding.L,
						bottom = Ui.Padding.L,
					),
				maxLines = if (showImages) CARD_TAG_LINES else Int.MAX_VALUE,
				horizontalArrangement = Arrangement.spacedBy(6.dp),
				verticalArrangement = Arrangement.spacedBy(6.dp),
			) {
				CompositionLocalProvider(LocalHdInRegion provides tonal) {
					sortedTags.forEach { tag ->
						val isActive = tag in activeTags
						HdTagChip(
							label = tag,
							active = isActive,
							onClick = { onTagClick(tag) },
						)
					}
				}
			}
		}
	}
}

/** The most images a card that shows them draws; the rest are named. */
const val CARD_IMAGES = 3

/** The longest preview, in characters, a bounded browse card draws. */
const val CARD_TEXT_LIMIT = 2000

/** The tallest a bounded browse card's body grows, below any hero. */
val CardMaxHeight = 480.dp

/** The most rows of tags a bounded browse card wraps to, so they can't push its preview out. */
const val CARD_TAG_LINES = 3

private val CardFade = 48.dp

/**
 * Measures the content at its full height but takes no more than it is given, clipping the rest and
 * fading out the bottom [fade] when it overflows.
 */
internal fun Modifier.fadeOverflow(fade: Dp = CardFade): Modifier = this then FadeOverflowElement(fade)

private data class FadeOverflowElement(val fade: Dp) : ModifierNodeElement<FadeOverflowNode>() {
	override fun create() = FadeOverflowNode(fade)

	override fun update(node: FadeOverflowNode) {
		node.fade = fade
		node.invalidateDraw()
	}
}

private class FadeOverflowNode(var fade: Dp) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {
	/** The height shown, while the content is taller; null while it fits. */
	private var shownHeight: Int? = null

	override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
		val placeable = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
		val height = placeable.height.coerceIn(constraints.minHeight, constraints.maxHeight)
		val shown = height.takeIf { placeable.height > it }
		if (shown != shownHeight) {
			shownHeight = shown
			invalidateDraw()
		}
		return layout(placeable.width, height) { placeable.place(0, 0) }
	}

	// The draw scope here is the size of the content, not of this node, so the cut comes from measure.
	override fun ContentDrawScope.draw() {
		val shown = shownHeight?.toFloat()
		if (shown == null) {
			drawContent()
			return
		}
		val content = this
		clipRect(bottom = shown) {
			drawContext.canvas.saveLayer(Rect(0f, 0f, size.width, shown), Paint())
			content.drawContent()
			drawRect(
				brush = Brush.verticalGradient(
					0f to Color.Black,
					1f to Color.Transparent,
					startY = shown - fade.toPx(),
					endY = shown,
				),
				blendMode = BlendMode.DstIn,
			)
			drawContext.canvas.restore()
		}
	}
}
