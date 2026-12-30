package com.darkrockstudios.apps.hammer.common.compose.plugin

import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdPasswordField
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdHairlineDropdown
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdHairlineField
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdHairlineToggleRow
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.composeui.resources.*
import com.darkrockstudios.apps.hammer.operations.plugin.SettingDeclaration
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** A plugin's declared settings as a form, one field per declaration in order. */
@Composable
fun ColumnScope.DeclaredSettingsForm(
	declarations: List<SettingDeclaration>,
	values: JsonObject,
	onChange: (key: String, value: JsonPrimitive) -> Unit,
	enabled: Boolean = true,
) {
	declarations.forEach { setting ->
		val label = setting.label
		val hint = setting.hint
		val value = values[setting.key]?.jsonPrimitive ?: setting.default
		when (setting) {
			is SettingDeclaration.Toggle -> HdHairlineToggleRow(
				checked = value.booleanOrNull ?: setting.defaultValue,
				onCheckedChange = { onChange(setting.key, JsonPrimitive(it)) },
				label = label,
				hint = hint,
				warning = if (setting.danger) Res.string.plugin_setting_danger.get() else null,
				enabled = enabled,
			)

			is SettingDeclaration.Choice -> HdHairlineDropdown(
				title = label,
				options = setting.options,
				selected = setting.options.first { it.value == value.content },
				onSelect = { onChange(setting.key, JsonPrimitive(it.value)) },
				label = { option -> option.label },
				enabled = enabled,
			)

			is SettingDeclaration.Number -> Column {
				NumberField(setting, label, value.longOrNull ?: setting.defaultValue, enabled) { onChange(setting.key, JsonPrimitive(it)) }
				FieldHint(hint)
			}

			is SettingDeclaration.Secret -> Column {
				var shown by remember(setting.key) { mutableStateOf(false) }
				HdPasswordField(
					label = label,
					value = value.content,
					onValueChange = { onChange(setting.key, JsonPrimitive(it)) },
					visible = shown,
					onVisibleChange = { shown = it },
					enabled = enabled,
				)
				FieldHint(hint)
			}

			is SettingDeclaration.Text -> Column {
				HdHairlineField(
					label = label,
					value = value.content,
					onValueChange = { onChange(setting.key, JsonPrimitive(it)) },
					singleLine = !setting.multiline,
					enabled = enabled,
				)
				FieldHint(hint)
			}
		}
	}
}

// Under the field, as a toggle row shows its hint: a plugin's hints are sentences, too long for the
// field's own hint beside its label.
@Composable
internal fun FieldHint(hint: String?) {
	if (hint == null) return
	Text(text = hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Keeps what was typed while it is not yet a valid number, and only reports valid ones. */
@Composable
private fun NumberField(
	setting: SettingDeclaration.Number,
	label: String,
	value: Long,
	enabled: Boolean,
	onChange: (Long) -> Unit,
) {
	var typed by remember(value) { mutableStateOf(value.toString()) }
	val parsed = typed.toLongOrNull()?.let { setting.accept(JsonPrimitive(it))?.longOrNull }
	HdHairlineField(
		label = label,
		value = typed,
		onValueChange = { entered ->
			typed = entered
			entered.toLongOrNull()?.let { number -> setting.accept(JsonPrimitive(number))?.longOrNull?.let(onChange) }
		},
		error = if (parsed == null) rangeText(setting) else null,
		keyboardType = KeyboardType.Number,
		enabled = enabled,
	)
}

@Composable
private fun rangeText(setting: SettingDeclaration.Number): String {
	val min = setting.min
	val max = setting.max
	return when {
		min != null && max != null -> Res.string.plugin_setting_range.get(min, max)
		min != null -> Res.string.plugin_setting_min.get(min)
		max != null -> Res.string.plugin_setting_max.get(max)
		else -> Res.string.plugin_setting_whole_number.get()
	}
}
