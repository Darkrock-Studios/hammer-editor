package com.darkrockstudios.apps.hammer.common.preview.sceneeditor

import androidx.compose.runtime.Composable
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.compose.entitypicker.EntityPickerCard
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogFilter
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogItem
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogKind
import com.darkrockstudios.apps.hammer.common.preview.PreviewScrim
import com.darkrockstudios.apps.hammer.common.storyeditor.sceneeditor.markDismissed
import com.darkrockstudios.apps.hammer.scene_editor_metadata_references_add_dialog_title

/** Adding encyclopedia references from the scene info panel, over a scrim. */
@Composable
internal fun AddReferenceScrimPreview() {
	fun entry(id: Int, name: String, type: EntryType, vararg aliases: String) =
		CatalogItem(CatalogKind.Entry, id, name, aliases = aliases.toList(), entryType = type)

	val alandra = entry(1, "Alandra Vey", EntryType.PERSON, "The Heir")
	val items = listOf(
		alandra,
		entry(2, "Bastion Roke", EntryType.PERSON),
		entry(3, "The Ferryman", EntryType.PERSON),
		entry(4, "The Sunken Quarter", EntryType.PLACE),
	)
	PreviewScrim {
		EntityPickerCard(
			title = Res.string.scene_editor_metadata_references_add_dialog_title.get(),
			items = markDismissed(items, dismissedIds = setOf(3)),
			filter = CatalogFilter(kinds = setOf(CatalogKind.Entry)),
			multiple = true,
			selected = listOf(alandra.ref),
			onSelectedChange = {},
			tabs = listOf(CatalogKind.Entry),
			tab = CatalogKind.Entry,
			onTabChange = {},
			query = "",
			onQueryChange = {},
			onClose = {},
		)
	}
}
