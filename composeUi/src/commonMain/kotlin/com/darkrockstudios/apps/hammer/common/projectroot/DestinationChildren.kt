package com.darkrockstudios.apps.hammer.common.projectroot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import com.arkivanov.decompose.Child
import com.arkivanov.decompose.extensions.compose.stack.Children
import com.arkivanov.decompose.extensions.compose.stack.animation.StackAnimation
import com.arkivanov.decompose.router.stack.ChildStack

/**
 * [Children] forgets a child's saved UI state once it leaves the shown [stack]. Destinations kept
 * alive below Home are not shown, so their state is held here until they leave [liveKeys].
 */
@Composable
internal fun <C : Any, T : Any> DestinationChildren(
	stack: ChildStack<C, T>,
	liveKeys: Set<String>,
	modifier: Modifier = Modifier,
	animation: StackAnimation<C, T>? = null,
	content: @Composable (child: Child.Created<C, T>) -> Unit,
) {
	val holder = rememberSaveableStateHolder()
	val held = remember(holder) { HeldKeys(liveKeys) }
	DisposableEffect(holder, liveKeys) {
		(held.keys - liveKeys).forEach(holder::removeState)
		held.keys = liveKeys
		onDispose {}
	}

	Children(stack = stack, modifier = modifier, animation = animation) { child ->
		holder.SaveableStateProvider(child.key) { content(child) }
	}
}

private class HeldKeys(var keys: Set<String>)
