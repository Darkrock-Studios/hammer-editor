package com.darkrockstudios.apps.hammer.common.compose.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.engraving_placeholder_label
import kotlin.math.sqrt

/**
 * "No image" placeholder: 45° hatched stripes + `[ENGRAVING · NAME]`.
 * Uses `outlineVariant` so it tints with any surface tone.
 *
 * [compact] suits narrow frames: it drops the `ENGRAVING ·` prefix and centres `[NAME]`,
 * wrapping only between words.
 */
@Composable
fun HdEngravingPlaceholder(
	label: String,
	modifier: Modifier = Modifier,
	compact: Boolean = false,
) {
	val stripeColor = MaterialTheme.colorScheme.outlineVariant
	val backgroundColor = MaterialTheme.colorScheme.surfaceVariant

	Box(
		modifier = modifier
			.background(backgroundColor)
			.clipToBounds()
			.drawBehind { drawEngravingStripes(stripeColor) },
		contentAlignment = Alignment.Center,
	) {
		if (compact) {
			HdMonoLabel(
				text = "[$label]",
				color = MaterialTheme.colorScheme.outline,
				textAlign = TextAlign.Center,
				modifier = Modifier.padding(horizontal = 8.dp),
			)
		} else {
			HdMonoLabel(
				text = Res.string.engraving_placeholder_label.get(label),
				color = MaterialTheme.colorScheme.outline,
				textAlign = TextAlign.Center,
				modifier = Modifier.padding(horizontal = 16.dp),
			)
		}
	}
}

/** The placeholder's 45° hatching in [color], across the whole draw area. */
internal fun DrawScope.drawEngravingStripes(color: Color) {
	val strokeWidth = 1.dp.toPx()
	val diagonal = sqrt(size.width * size.width + size.height * size.height)
	val step = 12.dp.toPx()
	var offset = -diagonal
	while (offset < diagonal) {
		drawLine(
			color = color,
			start = Offset(offset, 0f),
			end = Offset(offset + size.height, size.height),
			strokeWidth = strokeWidth,
			cap = StrokeCap.Square,
		)
		offset += step
	}
}
