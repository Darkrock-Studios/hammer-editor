package com.darkrockstudios.apps.hammer.common.storyeditor.sceneeditor

import com.darkrockstudios.apps.hammer.operations.plugin.ActionPlace
import com.darkrockstudios.apps.hammer.common.compose.plugin.PluginActionMenuItems
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement.Start
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Alignment.Companion.CenterVertically
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.arkivanov.decompose.extensions.compose.subscribeAsState
import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditor
import com.darkrockstudios.apps.hammer.common.compose.RootSnackbarHostState
import com.darkrockstudios.apps.hammer.common.compose.TopAppBarDropdownMenu
import com.darkrockstudios.apps.hammer.common.compose.Ui
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdHairlineField
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdUnsavedBadge
import com.darkrockstudios.apps.hammer.common.compose.rememberStrRes
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import kotlinx.coroutines.launch

@Composable
actual fun EditorTopBar(
	component: SceneEditor,
	rootSnackbar: RootSnackbarHostState,
	onToggleMetadata: () -> Unit,
) {
	val strRes = rememberStrRes()
	val state by component.state.subscribeAsState()
	val scope = rememberCoroutineScope()

	Row(
		verticalAlignment = CenterVertically,
		horizontalArrangement = Start
	) {
		if (state.isEditingName) {
			var editSceneNameValue by remember { mutableStateOf(state.sceneItem.name) }

			HdHairlineField(
				label = Res.string.scene_editor_name_hint.get(),
				value = editSceneNameValue,
				onValueChange = { editSceneNameValue = it },
				modifier = Modifier
					.weight(1f)
					.padding(horizontal = Ui.Padding.XL, vertical = Ui.Padding.S),
				singleLine = true,
			)
			IconButton(onClick = { scope.launch { component.changeSceneName(editSceneNameValue) } }) {
				Icon(
					Icons.Filled.Check,
					Res.string.scene_editor_rename_button.get(),
					tint = MaterialTheme.colorScheme.primary,
				)
			}
			IconButton(onClick = component::endSceneNameEdit) {
				Icon(
					Icons.Filled.Close,
					Res.string.scene_editor_cancel_button.get(),
					tint = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
		} else {
			ClickableText(
				AnnotatedString(state.sceneItem.name),
				modifier = Modifier.padding(
					horizontal = Ui.Padding.XL,
					vertical = Ui.Padding.S,
				)
					.weight(1f),
				onClick = { component.beginSceneNameEdit() },
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
				style = MaterialTheme.typography.headlineSmall
					.copy(
						color = MaterialTheme.colorScheme.onBackground,
					),
			)

			val unsaved = state.sceneBuffer?.dirty == true
			if (unsaved) {
				Row(
					modifier = Modifier.width(IntrinsicSize.Min),
					horizontalArrangement = Arrangement.End,
				) {
					HdUnsavedBadge(
						text = Res.string.scene_editor_unsaved_chip.get(),
						modifier = Modifier.align(Alignment.CenterVertically)
					)

					Spacer(modifier = Modifier.weight(1f))

					IconButton(onClick = {
						scope.launch {
							if (component.storeSceneContent()) {
								rootSnackbar.showSnackbar(strRes.get(Res.string.scene_editor_toast_save_successful))
							}
						}
					}) {
						Icon(
							Icons.Outlined.Save,
							contentDescription = Res.string.scene_editor_save_button.get(),
							tint = MaterialTheme.colorScheme.onSurface
						)
					}
				}
			}

			IconButton(onClick = onToggleMetadata) {
				Icon(
					imageVector = Icons.Outlined.Info,
					contentDescription = Res.string.scene_editor_metadata_button.get(),
					tint = MaterialTheme.colorScheme.onSurfaceVariant
				)
			}

			IconButton(onClick = component::readScene) {
				Icon(
					imageVector = Icons.AutoMirrored.Outlined.MenuBook,
					contentDescription = Res.string.scene_editor_menu_item_read.get(),
					tint = MaterialTheme.colorScheme.onSurfaceVariant
				)
			}

			IconButton(onClick = component::enterFocusMode, modifier = LocalFocusModeAnchor.current) {
				Icon(
					imageVector = Icons.Default.Fullscreen,
					contentDescription = Res.string.scene_editor_focus_mode_button.get(),
					tint = MaterialTheme.colorScheme.onSurfaceVariant
				)
			}

			IconButton(onClick = component::closeEditor) {
				Icon(
					imageVector = Icons.Default.Close,
					contentDescription = Res.string.scene_editor_menu_item_close.get(),
					tint = MaterialTheme.colorScheme.onSurfaceVariant
				)
			}

			TopAppBarDropdownMenu(
				menuItems = state.menuItems,
				extraItems = { close -> PluginActionMenuItems(ActionPlace.Scene, state.sceneItem.id, onChosen = close) },
			)
		}
	}
}
