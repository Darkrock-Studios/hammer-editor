package com.darkrockstudios.apps.hammer.common.preview.sceneeditor

import com.darkrockstudios.apps.hammer.common.components.nux.NoScreenTips
import com.darkrockstudios.apps.hammer.common.components.nux.ScreenTipsHost
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.darkrockstudios.apps.hammer.common.components.ToastMessage
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.SceneEditor
import com.darkrockstudios.apps.hammer.common.components.storyeditor.sceneeditor.scenemetadata.SceneMetadataPanel
import com.darkrockstudios.apps.hammer.common.components.timeline.TimelinePlacementLink
import com.darkrockstudios.apps.hammer.common.compose.rememberRootSnackbarHostState
import com.darkrockstudios.apps.hammer.common.data.SceneItem
import com.darkrockstudios.apps.hammer.common.data.Msg
import com.darkrockstudios.apps.hammer.common.data.PlatformRichText
import com.darkrockstudios.apps.hammer.common.data.SceneBuffer
import com.darkrockstudios.apps.hammer.common.data.SceneContent
import com.darkrockstudios.apps.hammer.common.data.UpdateSource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.preview.FakeImageInsert
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.preview.TABLET_HEIGHT_DP
import com.darkrockstudios.apps.hammer.common.preview.TABLET_WIDTH_DP
import com.darkrockstudios.apps.hammer.common.preview.TabletPreviewSurface
import com.darkrockstudios.apps.hammer.common.preview.fakeSceneItem
import com.darkrockstudios.apps.hammer.common.storyeditor.sceneeditor.SceneEditorUi
import com.darkrockstudios.libs.platformspellchecker.PlatformSpellChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import org.jetbrains.compose.resources.StringResource

@Preview
@Composable
fun ScreenSceneEditorUiPreview() {
	KoinApplicationPreview {
		val component = fakeSceneEditor()
		val rootSnackbar = rememberRootSnackbarHostState()
		SceneEditorUi(component, rootSnackbar)
	}
}

@Preview(widthDp = TABLET_WIDTH_DP, heightDp = TABLET_HEIGHT_DP)
@Composable
fun ScreenSceneEditorUiTabletPreview() {
	KoinApplicationPreview {
		val component = fakeSceneEditor()
		val rootSnackbar = rememberRootSnackbarHostState()
		TabletPreviewSurface {
			SceneEditorUi(component, rootSnackbar)
		}
	}
}

internal fun fakeSceneEditor(
	markdown: String = "The keeper steps off the ferry into a town that already knows his name.",
	spellChecker: PlatformSpellChecker? = null,
): SceneEditor = object : SceneEditor, ScreenTipsHost by NoScreenTips {
	override val state: Value<SceneEditor.State>
		get() = MutableValue(
			SceneEditor.State(
				sceneItem = fakeSceneItem(),
				sceneBuffer = SceneBuffer(
					content = SceneContent(
						scene = fakeSceneItem(),
						markdown = markdown
					),
					source = UpdateSource.Editor
				),
				isLoading = false,
				isSavingDraft = false,
				isEditingName = false,
				spellChecker = spellChecker,
			)
		)
	override var lastForceUpdate = MutableValue(0L)
	override val sceneMetadataComponent = object : SceneMetadataPanel {
		override val state = MutableValue(SceneMetadataPanel.State(fakeSceneItem()))
		override fun onSceneItemChanged(sceneItem: SceneItem) {}
		override fun updateOutline(text: String) {}
		override fun updateNotes(text: String) {}
		override fun updateDraftName(text: String) {}
		override fun validateDraftName(text: String) = true
		override fun dismissReference(entryId: Int) {}
		override fun restoreDismissedReference(entryId: Int) {}
		override fun addConfirmedReference(entryId: Int) {}
		override fun searchEntriesForAdd(query: String, types: Set<EntryType>, maxResults: Int) =
			emptyList<SceneMetadataPanel.AddSuggestion>()
		override fun navigateToEntry(entryDef: EntryDef) {}
		override fun addTags(input: String) {}
		override fun removeTag(tag: String) {}
		override fun showGlobalSearchForTag(tag: String) {}
		override fun showTimelinePlacement(placement: TimelinePlacementLink) {}
		override fun suggestTags(prefix: String, limit: Int) = emptyList<String>()
	}

	override fun addEditorMenu() {}
	override fun removeEditorMenu() {}
	override fun loadSceneContent() {}
	override fun addWordToDictionary(word: String) {}
	override val imageInsert = FakeImageInsert()
	override suspend fun storeSceneContent() = true
	override fun onContentChanged(content: PlatformRichText) {}
	override fun beginSceneNameEdit() {}
	override fun endSceneNameEdit() {}
	override suspend fun changeSceneName(newName: String) {}
	override fun beginSaveDraft() {}
	override fun endSaveDraft() {}
	override suspend fun saveDraft(draftName: String, newDraftName: String) = true
	override val toast = MutableSharedFlow<ToastMessage>()
	override fun showToast(scope: CoroutineScope, message: StringResource, vararg params: Any) {}
	override fun showToast(scope: CoroutineScope, message: String) {}
	override fun showToast(scope: CoroutineScope, message: Msg) {}
	override suspend fun showToast(message: StringResource, vararg params: Any) {}
	override suspend fun showToast(message: String) {}
	override suspend fun showToast(message: Msg) {}
	override fun closeEditor() {}
	override fun beginDelete() {}
	override fun endDelete() {}
	override fun doDelete() {}
	override fun beginArchive() {}
	override fun endArchive() {}
	override fun doArchive() {}
	override fun beginDiscard() {}
	override fun endDiscard() {}
	override fun doDiscard() {}
	override fun toggleMetadataPanelVisible() {}
	override fun toggleMetadataModal() {}
	override fun setLayoutMode(isWide: Boolean) {}

	override fun decreaseTextSize() {}
	override fun increaseTextSize() {}
	override fun resetTextSize() {}
	override fun setEditorMaxWidth(width: Float) {}
	override fun resetEditorMaxWidth() {}
	override fun enterFocusMode() {}
	override fun readScene() {}
}