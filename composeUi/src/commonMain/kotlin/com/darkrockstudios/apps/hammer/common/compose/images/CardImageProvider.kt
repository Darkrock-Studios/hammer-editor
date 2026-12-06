package com.darkrockstudios.apps.hammer.common.compose.images

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.compose.LocalCardImageProvider
import com.darkrockstudios.apps.hammer.common.compose.LocalImageNames
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdEngravingPlaceholder
import com.darkrockstudios.apps.hammer.common.compose.designsystem.drawEngravingStripes
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import com.darkrockstudios.apps.hammer.markdown_preview_image
import com.darkrockstudios.texteditor.richstyle.ImageBlockResource
import com.darkrockstudios.texteditor.richstyle.ImageProvider

/**
 * The images a card draws in a [frame] square: [LocalCardImageProvider], else [LocalImageProvider].
 * A failed image, such as a deleted one, is drawn as the [HdEngravingPlaceholder] labelled with its
 * name, else the localized placeholder, where the editor would draw a bare box. Null outside a project.
 */
@Composable
fun rememberCardImageProvider(frame: Dp): ImageProvider? {
	val delegate = LocalCardImageProvider.current ?: LocalImageProvider.current ?: return null
	val placeholderName = Res.string.markdown_preview_image.get()
	val imageNames = LocalImageNames.current
	val measurer = rememberTextMeasurer()
	val density = LocalDensity.current
	val layoutDirection = LocalLayoutDirection.current
	val colors = MaterialTheme.colorScheme
	val look = PlaceholderLook(
		background = colors.surfaceVariant,
		stripes = colors.outlineVariant,
		label = MaterialTheme.typography.labelSmall.copy(color = colors.outline, textAlign = TextAlign.Center),
	)
	val drawFailed: (String) -> ImageBitmap = remember(frame, placeholderName, imageNames, measurer, density, layoutDirection, look) {
		val drawn = mutableMapOf<String, ImageBitmap>()
		val sizePx = with(density) { frame.roundToPx() }
		val draw: (String) -> ImageBitmap = { source ->
			val name = ImageReferenceSyntax.parseId(source)?.let(imageNames)?.trim()?.ifEmpty { null } ?: placeholderName
			drawn.getOrPut(name) { drawPlaceholder(name, sizePx, density, layoutDirection, measurer, look) }
		}
		draw
	}
	val provider = remember(delegate) { FailurePlaceholderProvider(delegate, drawFailed) }
	SideEffect { provider.drawFailed = drawFailed }
	return provider
}

private data class PlaceholderLook(val background: Color, val stripes: Color, val label: TextStyle)

/** [delegate], with each failed image swapped for what [drawFailed] draws for its source. */
private class FailurePlaceholderProvider(
	private val delegate: ImageProvider,
	drawFailed: (source: String) -> ImageBitmap,
) : ImageProvider {
	var drawFailed by mutableStateOf(drawFailed)
	private val resolved = mutableMapOf<String, State<ImageBlockResource>>()

	override fun resolve(source: String): State<ImageBlockResource> = resolved.getOrPut(source) {
		val state = delegate.resolve(source)
		derivedStateOf {
			when (val resource = state.value) {
				is ImageBlockResource.Failed -> ImageBlockResource.Loaded(drawFailed(source))
				else -> resource
			}
		}
	}
}

private fun drawPlaceholder(
	name: String,
	sizePx: Int,
	density: Density,
	layoutDirection: LayoutDirection,
	measurer: TextMeasurer,
	look: PlaceholderLook,
): ImageBitmap {
	val bitmap = ImageBitmap(sizePx, sizePx)
	val size = Size(sizePx.toFloat(), sizePx.toFloat())
	CanvasDrawScope().draw(density, layoutDirection, Canvas(bitmap), size) {
		drawRect(look.background)
		drawEngravingStripes(look.stripes)
		val textBox = (sizePx - 2 * 8.dp.roundToPx()).coerceAtLeast(0)
		val layout = measurer.measure(
			text = "[${name.uppercase()}]",
			style = look.label,
			overflow = TextOverflow.Ellipsis,
			constraints = Constraints(maxWidth = textBox, maxHeight = textBox),
			layoutDirection = layoutDirection,
			density = density,
		)
		drawText(
			textLayoutResult = layout,
			topLeft = Offset((size.width - layout.size.width) / 2f, (size.height - layout.size.height) / 2f),
		)
	}
	return bitmap
}
