package com.darkrockstudios.apps.hammer.common.timeline

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.arkivanov.decompose.extensions.compose.subscribeAsState
import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.base.timeline.CalendarDef
import com.darkrockstudios.apps.hammer.base.timeline.StoryCalendar
import com.darkrockstudios.apps.hammer.base.timeline.TimelineKind
import com.darkrockstudios.apps.hammer.common.TextEditorDefaults
import com.darkrockstudios.apps.hammer.common.components.timeline.ViewTimeLineEvent
import com.darkrockstudios.apps.hammer.common.compose.*
import com.darkrockstudios.apps.hammer.common.compose.designsystem.*
import com.darkrockstudios.apps.hammer.common.compose.entitypicker.EntityPickerDialog
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.TimeLineEventError
import com.darkrockstudios.apps.hammer.common.data.timelinerepository.formatStoryDateRange
import com.darkrockstudios.apps.hammer.operations.plugin.ActionPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val TIME_LINE_VIEW_OPEN_SUBJECT_TAG = "timeline-view-open-subject"
const val TIME_LINE_VIEW_SUBJECT_MISSING_TAG = "timeline-view-subject-missing"
const val TIME_LINE_VIEW_SUBJECT_ARCHIVED_TAG = "timeline-view-subject-archived"
const val TIME_LINE_VIEW_LANE_TAG = "timeline-view-lane"
const val TIME_LINE_VIEW_MILESTONE_TAG = "timeline-view-milestone"
const val TIME_LINE_VIEW_START_TAG = "timeline-view-start"
const val TIME_LINE_VIEW_END_TAG = "timeline-view-end"
const val TIME_LINE_VIEW_WHEN_TAG = "timeline-view-when"
const val TIME_LINE_VIEW_FRAME_TAG = "timeline-view-frame"
const val TIME_LINE_VIEW_BODY_TAG = "timeline-view-body"
const val TIME_LINE_VIEW_MOVE_TAG = "timeline-view-move"
const val TIME_LINE_VIEW_ALSO_ON_TAG = "timeline-view-also-on"

fun timelineAlsoOnChipTag(timelineId: String) = "timeline-view-also-on-$timelineId"

private val ModalMaxWidth = TextEditorDefaults.MAX_WIDTH * 1.25f
private val ModalMaxHeight = 760.dp
private const val DIALOG_SCRIM_ALPHA = 0.32f
private const val DIALOG_CARD_FADE_MS = 140
private const val DIALOG_BACK_SHRINK = 0.1f

/** How long the dialog takes to grow out of an event's mark, or shrink back into it. */
internal const val DIALOG_MORPH_MS = 320

/** The shared bounds an event's mark on the drawing hands to the dialog opened from it. */
internal fun eventDialogKey(eventId: Int) = "timeline-event-dialog-$eventId"

/** The shared element an event's card shares with the full-screen event opened from it. */
internal fun eventCardKey(eventId: Int) = "timeline-card-$eventId"

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalLayoutApi::class)
@Composable
fun ViewTimeLineEventUi(
	component: ViewTimeLineEvent,
	modifier: Modifier = Modifier,
	scope: CoroutineScope,
	rootSnackbar: RootSnackbarHostState,
	sharedTransitionScope: SharedTransitionScope,
	animatedVisibilityScope: AnimatedVisibilityScope,
	dialog: Boolean = false,
	fromMark: Boolean = false,
	onFrame: (() -> Unit)? = null,
	dialogBackProgress: () -> Float = { 0f },
) {
	val strRes = rememberStrRes()
	val dispatcherDefault = rememberDefaultDispatcher()
	val state by component.state.subscribeAsState()
	val dateText by component.dateText.subscribeAsState()
	val event = state.event
	val isEditing = state.isEditing
	val isEvent = state.kind == TimelineKind.EVENT
	var pickingReferences by remember { mutableStateOf(false) }

	val saveChanges: () -> Unit = {
		if (event != null) {
			scope.launch(dispatcherDefault) {
				val error = component.saveEdit()
				val message = if (error == TimeLineEventError.NONE) {
					strRes.get(Res.string.timeline_view_toast_save_success)
				} else {
					error.toastText(strRes) ?: strRes.get(Res.string.timeline_view_toast_save_failure)
				}
				launch { rootSnackbar.showSnackbar(message) }
			}
		}
	}

	// As a dialog the event sits on a scrim over the drawing; a tap on the scrim closes it.
	val scrim = MaterialTheme.colorScheme.scrim
	val backdrop = if (dialog) {
		Modifier
			// Thins as a back gesture pulls the dialog away.
			.drawBehind { drawRect(scrim.copy(alpha = DIALOG_SCRIM_ALPHA * (1f - dialogBackProgress() / 2f))) }
			.clickable(interactionSource = null, indication = null) { component.confirmClose() }
	} else {
		Modifier.background(MaterialTheme.colorScheme.surfaceDim)
	}
	Box(
		modifier = modifier
			.fillMaxSize()
			.saveShortcutModifier { if (isEditing) saveChanges() }
			.then(backdrop),
		contentAlignment = Alignment.TopCenter,
	) {
		with(sharedTransitionScope) {
			Column(
				modifier = Modifier
					.padding(Ui.Padding.XL)
					.widthIn(max = ModalMaxWidth)
					.heightIn(max = ModalMaxHeight)
					.fillMaxWidth()
					.then(if (isEditing && isEvent) Modifier.fillMaxHeight() else Modifier)
					.then(
						if (dialog) {
							// A back gesture shrinks the card as it pulls, and a tap on the card is kept
							// from reaching the scrim.
							markMorph(eventDialogKey(component.eventId), animatedVisibilityScope)
								.graphicsLayer {
									val scale = 1f - DIALOG_BACK_SHRINK * dialogBackProgress()
									scaleX = scale
									scaleY = scale
								}
								.cardFrame()
								.pointerInput(Unit) { detectTapGestures() }
						} else if (fromMark) {
							markMorph(eventCardKey(component.eventId), animatedVisibilityScope).cardFrame()
						} else {
							Modifier
								.cardFrame()
								.sharedElement(
									sharedContentState = rememberSharedContentState(eventCardKey(component.eventId)),
									animatedVisibilityScope = animatedVisibilityScope,
								)
						}
					),
			) {
				CollapseWhileTyping(enabled = isEditing) {
					Column {
						CrumbRow(
							onClose = { component.confirmClose() },
							onFrame = onFrame.takeIf { !isEditing },
							menuSlot = { DetailViewDropdownMenu(state.menuItems, ActionPlace.Event, event?.id) },
						)

						HorizontalDivider(
							thickness = Dp.Hairline,
							color = MaterialTheme.colorScheme.outlineVariant,
						)
					}
				}

				StampRow(
					isEditing = isEditing,
					state = state,
					savedDate = storedWhen(state),
					sharedTransitionScope = sharedTransitionScope,
					animatedVisibilityScope = animatedVisibilityScope,
					onEdit = { component.beginEdit() },
					onSave = saveChanges,
					onCancel = { component.confirmDiscard() },
					onMove = if (event != null && state.moveTargets.isNotEmpty()) component::startMove else null,
				)

				HorizontalDivider(
					thickness = 2.dp,
					color = MaterialTheme.colorScheme.outline,
				)

				when {
					isEditing && isEvent -> {
						EditBody(
							state = state,
							component = component,
							dateText = dateText,
							eventText = remember { component.contentText.value },
							onAddReferences = { pickingReferences = true },
							modifier = Modifier.weight(1f),
						)

						LiveEventStatusFooter(component)
					}

					isEditing -> {
						PlacementFields(
							state = state,
							component = component,
							dateText = dateText,
							modifier = Modifier
								.weight(1f, fill = false)
								.verticalScroll(rememberScrollState())
								.padding(Ui.Padding.XL),
						)
					}

					isEvent -> {
						val eventText by component.contentText.subscribeAsState()
						ViewBody(
							state = state,
							eventText = eventText,
							onEnterEdit = { component.beginEdit() },
							onTagClick = component::showGlobalSearchForTag,
							onTagRemove = { tag -> scope.launch { component.removeTag(tag) } },
							onOpenReference = component::openReference,
							sharedTransitionScope = sharedTransitionScope,
							animatedVisibilityScope = animatedVisibilityScope,
							modifier = Modifier.weight(1f, fill = false),
						)

						ViewFolioFooter(event = event, eventText = eventText)
					}

					else -> {
						PlacementBody(
							state = state,
							onOpenSubject = component::openSubject,
							onOpenReference = component::openReference,
							onShowPlacement = component::showPlacement,
							modifier = Modifier.weight(1f, fill = false),
						)

						ViewFolioFooter(event = event, eventText = null)
					}
				}
			}
		}
	}

	EntityPickerDialog(
		visible = pickingReferences,
		title = Res.string.timeline_references_pick_title.get(),
		items = remember(state.catalog, event?.id) { state.catalog.filter { it.id != event?.id } },
		filter = ReferenceFilter,
		multiple = true,
		selected = remember(state.references) { state.references.map { it.ref } },
		onSelectedChange = { refs ->
			applyReferencePicks(state.references, refs, state.catalog, component::addReference, component::removeReference)
		},
		onDismiss = { pickingReferences = false },
	)

	MoveToTimelineDialog(
		visible = state.confirmMove,
		targets = state.moveTargets,
		onMove = { target, start, end ->
			// Read before moving: the target leaves the move targets once the event is on it.
			val name = state.moveTargets.firstOrNull { it.id == target }?.name.orEmpty()
			val error = withContext(dispatcherDefault) { component.moveToTimeline(target, start, end) }
			if (error == TimeLineEventError.NONE) {
				scope.launch { rootSnackbar.showSnackbar(strRes.get(Res.string.timeline_move_done, name)) }
			}
			error
		},
		onDismiss = { component.cancelMove() },
	)

	if (state.confirmClose) {
		SimpleConfirm(
			title = Res.string.timeline_view_discard_title.get(),
			message = Res.string.timeline_view_discard_message.get(),
			positiveButton = Res.string.timeline_view_discard_confirm.get(),
			negativeButton = Res.string.timeline_view_discard_keep.get(),
			destructive = true,
			kind = Res.string.confirm_kind_discard.get(),
			onDismiss = { component.cancelClose() }
		) {
			component.closeEvent()
		}
	}

	if (state.confirmDiscard) {
		SimpleConfirm(
			title = Res.string.timeline_view_discard_title.get(),
			message = Res.string.timeline_view_discard_message.get(),
			positiveButton = Res.string.timeline_view_discard_confirm.get(),
			negativeButton = Res.string.timeline_view_discard_keep.get(),
			destructive = true,
			kind = Res.string.confirm_kind_discard.get(),
			onDismiss = { component.cancelDiscard() }
		) {
			component.discardEdit()
		}
	}

	if (state.confirmDelete) {
		SimpleConfirm(
			title = Res.string.timeline_view_confirm_delete_title.get(),
			message = Res.string.timeline_view_confirm_delete_message.get(),
			positiveButton = Res.string.timeline_view_confirm_delete_button.get(),
			negativeButton = Res.string.timeline_view_confirm_cancel.get(),
			destructive = true,
			kind = Res.string.confirm_kind_delete.get(),
			onDismiss = { component.endDeleteEvent() }
		) {
			scope.launch {
				component.deleteEvent()
			}
		}
	}
}

/**
 * The whole card, frame and all, grows out of an event's mark on the drawing and shrinks back into
 * it, laid out afresh at each size and staying opaque until it has nearly landed. Shared bounds
 * rather than an element, so the card stays drawn on the way back into the mark, which has nothing
 * of its own to draw.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SharedTransitionScope.markMorph(key: String, animatedVisibilityScope: AnimatedVisibilityScope): Modifier =
	Modifier.sharedBounds(
		sharedContentState = rememberSharedContentState(key),
		animatedVisibilityScope = animatedVisibilityScope,
		enter = fadeIn(tween(DIALOG_CARD_FADE_MS)),
		exit = fadeOut(tween(DIALOG_CARD_FADE_MS, delayMillis = DIALOG_MORPH_MS - DIALOG_CARD_FADE_MS)),
		boundsTransform = { _, _ -> tween(DIALOG_MORPH_MS, easing = FastOutSlowInEasing) },
		resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
	)

/** The card's surface and hairline frame. */
@Composable
private fun Modifier.cardFrame(): Modifier = this
	.background(MaterialTheme.colorScheme.surface)
	.border(width = Dp.Hairline, color = MaterialTheme.colorScheme.outlineVariant, shape = RectangleShape)

/** The stored "when": the dates on a DATED timeline when they fit its calendar, else the label. */
@Composable
private fun storedWhen(state: ViewTimeLineEvent.State): String? {
	val event = state.event ?: return null
	val start = event.start
	if (state.isDated && start != null) {
		val calendar = state.calendar ?: CalendarDef()
		if (StoryCalendar.validate(calendar, start) == null) {
			return formatStoryDateRange(calendar, start, event.end, rememberStoryDateWords())
		}
	}
	return event.label
}

/** The edit footer, subscribed on its own so typing recomposes only it. */
@Composable
private fun LiveEventStatusFooter(component: ViewTimeLineEvent) {
	val text by component.contentText.subscribeAsState()
	EditStatusFooter(text = text)
}
