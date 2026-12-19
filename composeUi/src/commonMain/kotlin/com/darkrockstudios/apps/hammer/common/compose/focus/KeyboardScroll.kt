package com.darkrockstudios.apps.hammer.common.compose.focus

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val LineStep = 48.dp

/**
 * Makes a [androidx.compose.foundation.verticalScroll] area a focus stop that scrolls on Up/Down
 * (a line), PageUp/PageDown (a screen), Home and End. Put it before the `verticalScroll`.
 */
@Composable
fun Modifier.keyboardScroll(state: ScrollState, focusRequester: FocusRequester): Modifier {
	val scope = rememberCoroutineScope()
	val line = with(LocalDensity.current) { LineStep.toPx() }
	return this
		.focusRequester(focusRequester)
		.onKeyEvent { event ->
			if (!event.isBareKeyDown()) return@onKeyEvent false
			val page = state.viewportSize.toFloat()
			when (event.key) {
				// Instant, so a held arrow's repeats don't cancel each other's animation.
				Key.DirectionDown -> scope.launch { state.scrollBy(line) }
				Key.DirectionUp -> scope.launch { state.scrollBy(-line) }
				Key.PageDown -> scope.launch { state.animateScrollBy(page) }
				Key.PageUp -> scope.launch { state.animateScrollBy(-page) }
				Key.MoveHome -> scope.launch { state.animateScrollTo(0) }
				Key.MoveEnd -> scope.launch { state.animateScrollTo(state.maxValue) }
				else -> return@onKeyEvent false
			}
			true
		}
		.focusable()
}

/** Lines a LazyColumn page stops short of a full screen. */
private const val PAGE_OVERLAP_LINES = 2

/**
 * Makes a [androidx.compose.foundation.lazy.LazyColumn] a focus stop that scrolls on Up/Down
 * (a [lineHeight]), PageUp/PageDown, Home and End. Put it before the list's own modifiers.
 *
 * A page is a screen less [PAGE_OVERLAP_LINES] lines, so the line that was cut off at the bottom
 * lands whole below the top edge instead of straddling it. It sees keys before its children,
 * because selectable text inside the list takes the same keys to move its caret.
 */
@Composable
fun Modifier.keyboardScroll(
	state: LazyListState,
	focusRequester: FocusRequester,
	lineHeight: TextUnit,
): Modifier {
	val scope = rememberCoroutineScope()
	val line = with(LocalDensity.current) { lineHeight.toPx() }
	return this
		.focusRequester(focusRequester)
		.onPreviewKeyEvent { event ->
			if (!event.isBareKeyDown()) return@onPreviewKeyEvent false
			val page = (state.layoutInfo.viewportSize.height - PAGE_OVERLAP_LINES * line).coerceAtLeast(line)
			when (event.key) {
				// Instant, so a held arrow's repeats don't cancel each other's animation.
				Key.DirectionDown -> scope.launch { state.scrollBy(line) }
				Key.DirectionUp -> scope.launch { state.scrollBy(-line) }
				Key.PageDown -> scope.launch { state.animateScrollBy(page) }
				Key.PageUp -> scope.launch { state.animateScrollBy(-page) }
				Key.MoveHome -> scope.launch { state.animateScrollToItem(0) }
				Key.MoveEnd -> scope.launch { state.animateScrollToItem(state.layoutInfo.totalItemsCount - 1) }
				else -> return@onPreviewKeyEvent false
			}
			true
		}
		.focusable()
}
