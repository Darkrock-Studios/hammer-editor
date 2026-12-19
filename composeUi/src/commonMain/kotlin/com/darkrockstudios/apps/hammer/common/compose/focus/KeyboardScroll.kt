package com.darkrockstudios.apps.hammer.common.compose.focus

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
			if (state.scrollLine(event.key, line, scope)) return@onKeyEvent true
			val page = state.viewportSize.toFloat()
			when (event.key) {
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

/** Up/Down by [line], instantly, so a held arrow's repeats don't cancel each other's animation. */
private fun ScrollableState.scrollLine(key: Key, line: Float, scope: CoroutineScope): Boolean {
	val delta = when (key) {
		Key.DirectionDown -> line
		Key.DirectionUp -> -line
		else -> return false
	}
	scope.launch { scrollBy(delta) }
	return true
}

/** Lines a LazyColumn page stops short of a full screen. */
private const val PAGE_OVERLAP_LINES = 2

/**
 * Makes a [androidx.compose.foundation.lazy.LazyColumn] a focus stop that scrolls on Up/Down
 * (a [lineHeight]) and PageUp/PageDown, a page stopping [PAGE_OVERLAP_LINES] short of a screen
 * so the line cut off at the bottom lands whole at the top. Put it before the list's own modifiers.
 *
 * Pages animate, because a single jump stops short at rows not yet measured, and a page key during
 * a page's animation is dropped, as cutting it short would misalign the page.
 *
 * Keys are taken on the way down, ahead of the list's own full-screen paging and of selectable
 * text, which claims them for a caret it never draws; on Android that text claims them before the
 * soft keyboard, so the list does too.
 */
@Composable
fun Modifier.keyboardScroll(
	state: LazyListState,
	focusRequester: FocusRequester,
	lineHeight: TextUnit,
): Modifier {
	val scope = rememberCoroutineScope()
	val line = with(LocalDensity.current) { lineHeight.toPx() }
	val keys = remember(state, scope, line) { LazyListKeyScroll(state, scope, line) }
	return this
		.focusRequester(focusRequester)
		.onPreInterceptKeyBeforeSoftKeyboard(keys::onKey)
		.onPreviewKeyEvent(keys::onKey)
		.focusable()
}

private class LazyListKeyScroll(
	private val state: LazyListState,
	private val scope: CoroutineScope,
	private val line: Float,
) {
	private var paging: Job? = null

	fun onKey(event: KeyEvent): Boolean {
		if (!event.isBareKeyDown()) return false
		if (state.scrollLine(event.key, line, scope)) return true
		val direction = when (event.key) {
			Key.PageDown -> 1f
			Key.PageUp -> -1f
			else -> return false
		}
		if (paging?.isActive != true) {
			val page = (state.layoutInfo.viewportSize.height - PAGE_OVERLAP_LINES * line).coerceAtLeast(line)
			paging = scope.launch { state.animateScrollBy(direction * page) }
		}
		return true
	}
}
