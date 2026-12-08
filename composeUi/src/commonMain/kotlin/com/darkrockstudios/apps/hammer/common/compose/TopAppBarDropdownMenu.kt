package com.darkrockstudios.apps.hammer.common.compose

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment.Companion.TopEnd
import androidx.compose.ui.Modifier
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.components.menu.MenuItemDescriptor
import com.darkrockstudios.apps.hammer.common.compose.actions.ChordLabel
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdDropdownMenu
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.more_menu_button

@Composable
fun TopAppBarDropdownMenu(
	modifier: Modifier = Modifier,
	menuItems: Set<MenuItemDescriptor>,
	/** More items after [menuItems], given a function that closes the menu. */
	extraItems: @Composable (close: () -> Unit) -> Unit = {},
) {
	var expanded by rememberSaveable { mutableStateOf(false) }

	Box(modifier = modifier) {
		IconButton(
			modifier = LocalOverflowMenuAnchor.current,
			onClick = { expanded = true },
		) {
			Icon(
				Icons.Filled.MoreVert,
				contentDescription = Res.string.more_menu_button.get(),
				tint = MaterialTheme.colorScheme.onSurface
			)
		}

		HdDropdownMenu(
			modifier = Modifier.align(TopEnd),
			expanded = expanded,
			onDismissRequest = { expanded = false },
		) {
			menuItems.forEach { item ->
				DropdownMenuItem(
					text = { Text(item.label.get()) },
					trailingIcon = item.actionId?.let { id -> { ChordLabel(id) } },
					onClick = {
						expanded = false
						item.action(item.id)
					}
				)
			}
			extraItems { expanded = false }
		}
	}
}

/** Applied to the overflow button, for a screen to point a coach mark at it. */
val LocalOverflowMenuAnchor = compositionLocalOf<Modifier> { Modifier }
