package com.darkrockstudios.apps.hammer.common.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.darkrockstudios.apps.hammer.common.components.nux.ScreenTipsHost
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdCoachMarkAnchors
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdCoachMarkHost
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.arkivanov.decompose.extensions.compose.subscribeAsState
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.data.nux.NuxHint
import com.darkrockstudios.apps.hammer.scene_list_tip_context_menu_body
import com.darkrockstudios.apps.hammer.scene_list_tip_context_menu_title
import com.darkrockstudios.apps.hammer.scene_list_tip_dismiss
import com.darkrockstudios.apps.hammer.scene_list_tip_reorder_body
import com.darkrockstudios.apps.hammer.scene_list_tip_reorder_title
import com.darkrockstudios.apps.hammer.scene_list_tip_swipe_body
import com.darkrockstudios.apps.hammer.scene_list_tip_swipe_title
import com.darkrockstudios.apps.hammer.scene_list_tip_turn_off
import com.darkrockstudios.apps.hammer.scene_list_tip_turned_off
import com.darkrockstudios.apps.hammer.encyclopedia_tip_rename_body
import com.darkrockstudios.apps.hammer.encyclopedia_tip_rename_title
import com.darkrockstudios.apps.hammer.project_home_tip_export_body
import com.darkrockstudios.apps.hammer.project_home_tip_help_body
import com.darkrockstudios.apps.hammer.project_home_tip_help_title
import com.darkrockstudios.apps.hammer.project_home_tip_images_body
import com.darkrockstudios.apps.hammer.project_home_tip_images_title
import com.darkrockstudios.apps.hammer.project_home_tip_settings_body
import com.darkrockstudios.apps.hammer.project_home_tip_settings_title
import com.darkrockstudios.apps.hammer.project_home_tip_export_title
import com.darkrockstudios.apps.hammer.projects_list_tip_new_group_body
import com.darkrockstudios.apps.hammer.projects_list_tip_new_group_title
import com.darkrockstudios.apps.hammer.scene_editor_tip_drafts_body
import com.darkrockstudios.apps.hammer.scene_editor_tip_drafts_title
import com.darkrockstudios.apps.hammer.scene_editor_tip_focus_mode_body
import com.darkrockstudios.apps.hammer.scene_editor_tip_focus_mode_title
import com.darkrockstudios.apps.hammer.scene_editor_tip_format_menu_body
import com.darkrockstudios.apps.hammer.scene_editor_tip_format_menu_title
import com.darkrockstudios.apps.hammer.timeline_tip_hover_body
import com.darkrockstudios.apps.hammer.timeline_tip_hover_title
import com.darkrockstudios.apps.hammer.timeline_tip_peek_body
import com.darkrockstudios.apps.hammer.timeline_tip_peek_title
import com.darkrockstudios.apps.hammer.timeline_tip_switcher_body
import com.darkrockstudios.apps.hammer.timeline_tip_switcher_title
import org.jetbrains.compose.resources.StringResource

/**
 * Shows the first of [tips]'s offered hints whose element carries
 * `Modifier.hdCoachMarkAnchor(anchors, hint)`, so a tip waits for its element to be on screen.
 * Dismissing it, or turning tips off, goes back to [tips].
 */
@Composable
fun NuxTipHost(
	tips: ScreenTipsHost,
	anchors: HdCoachMarkAnchors,
	modifier: Modifier = Modifier.fillMaxSize(),
	rootSnackbar: RootSnackbarHostState? = LocalRootSnackbar.current,
	content: @Composable () -> Unit,
) {
	val offered by tips.offeredHints.subscribeAsState()
	val shown by remember(anchors) {
		derivedStateOf { offered.firstOrNull { anchors.isAnchored(it) } }
	}
	val turnedOffMessage = if (shown != null) Res.string.scene_list_tip_turned_off.get() else ""

	HdCoachMarkHost(
		anchors = anchors,
		activeKey = shown,
		title = shown?.titleRes?.get().orEmpty(),
		body = shown?.bodyRes?.get().orEmpty(),
		dismissLabel = if (shown != null) Res.string.scene_list_tip_dismiss.get() else "",
		onDismiss = { shown?.let(tips::dismissHint) },
		secondaryLabel = if (shown != null) Res.string.scene_list_tip_turn_off.get() else null,
		onSecondary = {
			tips.turnOffTips()
			rootSnackbar?.showSnackbar(turnedOffMessage)
		},
		modifier = modifier,
		content = content,
	)
}

private val NuxHint.titleRes: StringResource
	get() = when (this) {
		NuxHint.SceneListSwipeMenu -> Res.string.scene_list_tip_swipe_title
		NuxHint.SceneListContextMenu -> Res.string.scene_list_tip_context_menu_title
		NuxHint.SceneListReorder -> Res.string.scene_list_tip_reorder_title
		NuxHint.ProjectListNewGroup -> Res.string.projects_list_tip_new_group_title
		NuxHint.SceneEditorDrafts -> Res.string.scene_editor_tip_drafts_title
		NuxHint.SceneEditorFocusMode -> Res.string.scene_editor_tip_focus_mode_title
		NuxHint.SceneEditorFormatMenu -> Res.string.scene_editor_tip_format_menu_title
		NuxHint.EncyclopediaRenameEverywhere -> Res.string.encyclopedia_tip_rename_title
		NuxHint.TimelineSwitcher -> Res.string.timeline_tip_switcher_title
		NuxHint.TimelineEventPeek -> Res.string.timeline_tip_peek_title
		NuxHint.TimelineEventHover -> Res.string.timeline_tip_hover_title
		NuxHint.ProjectHomeHelp -> Res.string.project_home_tip_help_title
		NuxHint.ProjectHomeExport -> Res.string.project_home_tip_export_title
		NuxHint.ProjectHomeSettings -> Res.string.project_home_tip_settings_title
		NuxHint.ProjectHomeImages -> Res.string.project_home_tip_images_title
	}

private val NuxHint.bodyRes: StringResource
	get() = when (this) {
		NuxHint.SceneListSwipeMenu -> Res.string.scene_list_tip_swipe_body
		NuxHint.SceneListContextMenu -> Res.string.scene_list_tip_context_menu_body
		NuxHint.SceneListReorder -> Res.string.scene_list_tip_reorder_body
		NuxHint.ProjectListNewGroup -> Res.string.projects_list_tip_new_group_body
		NuxHint.SceneEditorDrafts -> Res.string.scene_editor_tip_drafts_body
		NuxHint.SceneEditorFocusMode -> Res.string.scene_editor_tip_focus_mode_body
		NuxHint.SceneEditorFormatMenu -> Res.string.scene_editor_tip_format_menu_body
		NuxHint.EncyclopediaRenameEverywhere -> Res.string.encyclopedia_tip_rename_body
		NuxHint.TimelineSwitcher -> Res.string.timeline_tip_switcher_body
		NuxHint.TimelineEventPeek -> Res.string.timeline_tip_peek_body
		NuxHint.TimelineEventHover -> Res.string.timeline_tip_hover_body
		NuxHint.ProjectHomeHelp -> Res.string.project_home_tip_help_body
		NuxHint.ProjectHomeExport -> Res.string.project_home_tip_export_body
		NuxHint.ProjectHomeSettings -> Res.string.project_home_tip_settings_body
		NuxHint.ProjectHomeImages -> Res.string.project_home_tip_images_body
	}
