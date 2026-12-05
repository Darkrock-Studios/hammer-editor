package com.darkrockstudios.apps.hammer.common.timeline

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Create
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.arkivanov.decompose.extensions.compose.experimental.stack.ChildStack
import com.arkivanov.decompose.extensions.compose.experimental.stack.animation.PredictiveBackParams
import com.arkivanov.decompose.extensions.compose.experimental.stack.animation.fade
import com.arkivanov.decompose.extensions.compose.experimental.stack.animation.stackAnimation
import com.arkivanov.decompose.extensions.compose.subscribeAsState
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.components.timeline.TimeLine
import com.darkrockstudios.apps.hammer.common.components.timeline.TimeLineOverview
import com.darkrockstudios.apps.hammer.common.compose.LocalRootFabState
import com.darkrockstudios.apps.hammer.common.compose.LocalScreenCharacteristic
import com.darkrockstudios.apps.hammer.common.compose.RootSnackbarHostState
import com.darkrockstudios.apps.hammer.common.compose.WindowWidthSizeClass
import com.darkrockstudios.apps.hammer.common.compose.focus.FocusFirstPaneOnArrival
import com.darkrockstudios.apps.hammer.common.compose.focus.PaneId
import com.darkrockstudios.apps.hammer.common.compose.focus.escapeToContainer
import com.darkrockstudios.apps.hammer.common.compose.focus.focusPane
import com.darkrockstudios.apps.hammer.common.compose.rememberStrRes
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdFab
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.timeline_create_event_button
import com.darkrockstudios.apps.hammer.timeline_deleted_left_behind
import com.arkivanov.essenty.backhandler.BackCallback
import com.darkrockstudios.apps.hammer.common.components.timeline.ViewTimeLineEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

const val TIME_LINE_EVENT_DIALOG_TAG = "timeline-event-dialog"

private const val DIALOG_FADE_IN_MS = 180

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun TimeLineUi(
	component: TimeLine,
	rootSnackbar: RootSnackbarHostState,
	modifier: Modifier = Modifier,
) {
	val scope = rememberCoroutineScope()
	val strRes = rememberStrRes()
	val state by component.stack.subscribeAsState()
	val destination = state.active.configuration
	FocusFirstPaneOnArrival(destination, enabled = destination is TimeLine.Config.TimeLineOverviewConfig)
	val dialog by component.eventDialog.subscribeAsState()
	val selection by component.selection.subscribeAsState()
	// Outlives the overview while an event or the create screen covers it, but not a switch of
	// timeline, whose drawing would otherwise show the last one's layout while it is laid out.
	val lastLayout = remember(component, selection) { LastTimelineLayout() }
	val switcher = remember(component) { TimelineSwitcherActions.of(component) }
	val compact = LocalScreenCharacteristic.current.windowWidthClass == WindowWidthSizeClass.Compact
	val overview = overviewState(state)
	// On a phone the event over the drawing is full screen, and morphs out of its mark and back into it.
	// Derived, so the timeline recomposes only when the answer changes, not on every overview update.
	val overDrawing by remember(overview) { derivedStateOf { overview?.value?.showsDrawing == true } }
	// A dialog the window has narrowed under moves to full screen, unless it holds an edit.
	val dialogEvent = dialog.child?.instance
	LaunchedEffect(compact, dialogEvent) {
		if (compact && dialogEvent != null && !dialogEvent.state.value.isEditing) {
			dialogEvent.closeEvent()
			component.showViewEvent(dialogEvent.eventId)
		}
	}

	SharedTransitionLayout(modifier = modifier.fillMaxSize()) {
		Box(modifier = Modifier.fillMaxSize()) {
			ChildStack(
				stack = state,
				modifier = Modifier,
				animation = stackAnimation(
					animator = fade(),
					predictiveBackParams = {
						PredictiveBackParams(
							backHandler = component.backHandler,
							onBack = component::onBack,
						)
					},
				),
			) { child ->
				when (val dest = child.instance) {
					is TimeLine.Destination.TimeLineOverviewDestination -> Box(
						modifier = Modifier.fillMaxSize().focusPane(PaneId.List),
					) {
						TimeLineOverviewUi(
							component = dest.component,
							scope = scope,
							viewEvent = component::showViewEvent,
							switcher = switcher,
							openEventDialog = component::showEventDialog,
							openedEventId = dialogEvent?.eventId,
							lastLayout = lastLayout,
							sharedTransitionScope = this@SharedTransitionLayout,
							animatedVisibilityScope = this@ChildStack,
							onOrphansLeft = { left ->
								scope.launch {
									rootSnackbar.showSnackbar(strRes.get(Res.plurals.timeline_deleted_left_behind, left, left))
								}
							},
						)
					}

					is TimeLine.Destination.ViewEventDestination -> {
						val eventId = dest.component.eventId
						// Asked again as the overview changes, since the event's rows may load after it opens.
						val canFrame by remember(dest.component, overview) {
							derivedStateOf {
								overview?.value
								component.canFrameEvent(eventId)
							}
						}
						ViewTimeLineEventUi(
							modifier = Modifier.align(Alignment.TopCenter)
								.escapeToContainer(PaneId.Detail)
								.focusPane(PaneId.Detail),
							component = dest.component,
							scope = scope,
							rootSnackbar = rootSnackbar,
							sharedTransitionScope = this@SharedTransitionLayout,
							animatedVisibilityScope = this@ChildStack,
							fromMark = compact && overDrawing,
							onFrame = if (canFrame) {
								{ component.frameEvent(eventId) }
							} else {
								null
							},
						)
					}

					is TimeLine.Destination.CreateEventDestination -> {
						CreateTimeLineEventUi(
							component = dest.component,
							scope = scope,
							modifier = Modifier.align(Alignment.TopCenter)
								.focusPane(PaneId.Detail),
							rootSnackbar = rootSnackbar,
						)
					}
				}
			}

			EventDialog(component = component, scope = scope, rootSnackbar = rootSnackbar)
			TimelineSwitcherDialogs(component)
		}
	}
}

/**
 * The event opened from the drawing, over the drawing on a scrim. Back (Escape on desktop) or a tap
 * on the scrim closes it, and a predictive back gesture shrinks it as it pulls. A span the drawing
 * can frame gets a Frame action that frames it and closes the dialog.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SharedTransitionScope.EventDialog(
	component: TimeLine,
	scope: CoroutineScope,
	rootSnackbar: RootSnackbarHostState,
) {
	val slot by component.eventDialog.subscribeAsState()
	AnimatedContent(
		targetState = slot.child?.instance,
		modifier = Modifier.fillMaxSize(),
		// No size transform: the scrim fills the pane from the first frame rather than growing into it.
		transitionSpec = {
			(fadeIn(tween(DIALOG_FADE_IN_MS)) togetherWith fadeOut(tween(DIALOG_MORPH_MS))).using(null)
		},
		contentKey = { it?.eventId },
		label = "timeline-event-dialog",
	) { dialog ->
		if (dialog == null) return@AnimatedContent
		val backProgress = rememberDialogBackProgress(component, dialog, isOpen = slot.child?.instance === dialog)
		val eventId = dialog.eventId
		val canFrame = remember(dialog) { component.canFrameEvent(eventId) }
		ViewTimeLineEventUi(
			component = dialog,
			scope = scope,
			rootSnackbar = rootSnackbar,
			sharedTransitionScope = this@EventDialog,
			animatedVisibilityScope = this,
			dialog = true,
			dialogBackProgress = { backProgress.value },
			onFrame = if (canFrame) {
				{ component.frameEvent(eventId) }
			} else {
				null
			},
			modifier = Modifier.testTag(TIME_LINE_EVENT_DIALOG_TAG),
		)
	}
}


/** The state of the timeline's overview, under whatever covers it. */
@Composable
private fun overviewState(
	stack: com.arkivanov.decompose.router.stack.ChildStack<*, TimeLine.Destination>,
): State<TimeLineOverview.State>? =
	stack.items.firstNotNullOfOrNull { (it.instance as? TimeLine.Destination.TimeLineOverviewDestination)?.component }
		?.state?.subscribeAsState()

/**
 * Follows a predictive back gesture over [dialog] while it is [isOpen] and not editing: the progress
 * rises as the gesture pulls, eases back to zero if it is cancelled, and holds where it was when the
 * gesture commits, so the closing card shrinks on from there. An edit keeps its own back handling,
 * which asks before discarding.
 */
@Composable
private fun rememberDialogBackProgress(component: TimeLine, dialog: ViewTimeLineEvent, isOpen: Boolean): Animatable<Float, *> {
	val progress = remember(dialog) { Animatable(0f) }
	val scope = rememberCoroutineScope()
	val editing = dialog.state.subscribeAsState().value.isEditing
	val callback = remember(dialog) {
		BackCallback(
			onBackProgressed = { event -> scope.launch { progress.snapTo(event.progress) } },
			onBackCancelled = { scope.launch { progress.animateTo(0f) } },
			onBack = component::closeEventDialog,
		)
	}
	SideEffect { callback.isEnabled = isOpen && !editing }
	DisposableEffect(callback) {
		component.backHandler.register(callback)
		onDispose { component.backHandler.unregister(callback) }
	}
	return progress
}

@Composable
fun TimelineFab(
	component: TimeLine,
	modifier: Modifier = Modifier,
) {
	val stack by component.stack.subscribeAsState()
	val dialog by component.eventDialog.subscribeAsState()
	when (val destination = stack.active.instance) {
		is TimeLine.Destination.TimeLineOverviewDestination -> {
			val overview by destination.component.state.subscribeAsState()
			// Nothing is created in the deleted-timeline bucket.
			if (dialog.child == null && !overview.isOrphans) {
				OverviewFab(
					scrolledDown = LocalRootFabState.current?.scrolledDown == true,
					onCreate = component::showCreateEvent,
					modifier = modifier,
				)
			}
		}

		is TimeLine.Destination.CreateEventDestination -> {

		}

		is TimeLine.Destination.ViewEventDestination -> {

		}
	}
}

/** Slides away while the reader scrolls down and returns as they scroll up. */
@Composable
private fun OverviewFab(
	scrolledDown: Boolean,
	onCreate: () -> Unit,
	modifier: Modifier = Modifier,
) {
	AnimatedVisibility(
		visible = !scrolledDown,
		enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
		exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
	) {
		HdFab(
			onClick = onCreate,
			icon = Icons.Default.Create,
			contentDescription = Res.string.timeline_create_event_button.get(),
			modifier = modifier.testTag(TIME_LINE_CREATE_TAG),
		)
	}
}
