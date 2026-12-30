package com.darkrockstudios.apps.hammer.common.preview.plugin

import com.darkrockstudios.apps.hammer.common.preview.previewScrim
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdHairlineProgressBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.common.compose.Ui
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdHairlineButton
import com.darkrockstudios.apps.hammer.common.compose.plugin.PageField
import com.darkrockstudios.apps.hammer.common.compose.plugin.PluginDialogSurface
import com.darkrockstudios.apps.hammer.operations.plugin.ActionField
import com.darkrockstudios.apps.hammer.operations.plugin.SettingDeclaration
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.composeui.resources.Res
import com.darkrockstudios.apps.hammer.composeui.resources.plugin_action_stop
import com.darkrockstudios.apps.hammer.composeui.resources.plugin_document_copy
import com.darkrockstudios.apps.hammer.composeui.resources.plugin_document_save

/**
 * A plugin action's page and its progress dialog, stacked over a scrim. Both share
 * [PluginDialogSurface]; the bodies stand in for what a plugin page draws.
 */
@Composable
internal fun PluginActionDialogsScrimPreview() {
	Column(
		modifier = Modifier
			.fillMaxSize()
			.previewScrim(),
		verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		PluginDialogSurface(title = "Point of view check", onClose = {}) {
			Text(
				text = "No point of view slips found in “The Harbour”. Every passage stays with the keeper.",
				style = MaterialTheme.typography.bodyLarge,
				modifier = Modifier.padding(Ui.Padding.XL),
			)
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.background(MaterialTheme.colorScheme.surfaceContainerLow)
					.padding(horizontal = Ui.Padding.XL, vertical = Ui.Padding.M),
				horizontalArrangement = Arrangement.spacedBy(Ui.Padding.M),
			) {
				Spacer(modifier = Modifier.weight(1f))
				HdHairlineButton(label = Res.string.plugin_document_copy.get(), onClick = {})
				HdHairlineButton(label = Res.string.plugin_document_save.get(), onClick = {}, emphasised = true)
			}
		}
		PluginDialogSurface(title = "Export to EPUB", onClose = null) {
			Column(modifier = Modifier.padding(Ui.Padding.XL), verticalArrangement = Arrangement.spacedBy(Ui.Padding.M)) {
				HdHairlineProgressBar(progress = 0.6f, modifier = Modifier.fillMaxWidth())
				Text(text = "Packing chapter 3 of 5", style = MaterialTheme.typography.bodyMedium)
				Row(modifier = Modifier.fillMaxWidth()) {
					Spacer(modifier = Modifier.weight(1f))
					HdHairlineButton(label = Res.string.plugin_action_stop.get(), onClick = {})
				}
			}
		}
	}
}

/** A page with a markdown field heading a group of fields, one of which calls the plugin when changed. */
@Composable
internal fun PluginActionPageScrimPreview() {
	val pos = ActionField.Setting(
		SettingDeclaration.Choice("pos", "Part of speech", "noun", listOf("noun" to "Noun", "verb" to "Verb").map { SettingDeclaration.Choice.Option(it.first, it.second) }),
		onChange = true,
	)
	val gender = ActionField.Setting(
		SettingDeclaration.Choice("gender", "Gender", "f", listOf("m" to "Masculine", "f" to "Feminine", "n" to "Neuter").map { SettingDeclaration.Choice.Option(it.first, it.second) })
	)
	val fields = listOf(
		ActionField.Text("lemma", "Word", defaultValue = "книга"),
		ActionField.Markdown("grammar", "### Grammar\n\nPick the part of speech first: the fields below follow it."),
		pos,
		gender,
		ActionField.Setting(SettingDeclaration.Toggle("animate", "Animate", false)),
	)
	Column(
		modifier = Modifier
			.fillMaxSize()
			.previewScrim(),
		verticalArrangement = Arrangement.Center,
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		PluginDialogSurface(title = "Add word", onClose = {}) {
			Column(modifier = Modifier.padding(Ui.Padding.XL), verticalArrangement = Arrangement.spacedBy(Ui.Padding.L)) {
				fields.forEach { field ->
					PageField(
						field = field,
						value = field.default,
						error = null,
						scenes = null,
						catalog = null,
						onChange = {},
						onPick = { _, _ -> },
						onRefused = {},
						maxFileBytes = null,
						onChooseScenes = {},
						onChooseEntity = {},
						enabled = true,
					)
				}
			}
		}
	}
}
