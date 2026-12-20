package com.darkrockstudios.apps.hammer.common.compose.designsystem

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.common.compose.theme.AppTheme
import com.darkrockstudios.apps.hammer.common.compose.theme.ProjectThemeOverride
import com.darkrockstudios.apps.hammer.common.preview.globalSettingsPreview
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Summed across RGB; about 8/255 per channel. */
private const val MinVisibleHoverChange = 0.1f

@OptIn(ExperimentalTestApi::class)
class HdIndicationTest {

	private var ink = Color.Unspecified

	/** Just inside the control's own hairline border, where the frame draws. */
	private fun SemanticsNodeInteractionsProvider.leftEdge(tag: String): Color {
		val pixels = onNodeWithTag(tag).captureToImage().toPixelMap()
		return pixels[1, pixels.height / 2]
	}

	private fun ComposeUiTest.showButtons() = setContent {
		AppTheme(globalSettingsPreview, useDarkTheme = false) {
			ink = MaterialTheme.colorScheme.onSurface
			Column {
				HdHairlineButton(label = "Cancel", onClick = {}, modifier = Modifier.testTag("cancel"))
				HdHairlineButton(label = "Create", onClick = {}, emphasised = true, modifier = Modifier.testTag("create"))
			}
		}
	}

	@Test
	fun `Tab onto a button frames it in ink`() = runComposeUiTest {
		showButtons()
		waitForIdle()
		val before = leftEdge("create")

		onRoot().performKeyInput { pressKey(Key.Tab) }
		onRoot().performKeyInput { pressKey(Key.Tab) }
		waitForIdle()

		onNodeWithTag("create").assertIsFocused()
		assertNotEquals(ink, before)
		assertEquals(ink, leftEdge("create"))
	}

	@Test
	fun `a click shows no frame`() = runComposeUiTest {
		showButtons()
		onRoot().performKeyInput { pressKey(Key.Tab) }
		waitForIdle()

		onNodeWithTag("create").performMouseInput { click() }
		onNodeWithTag("cancel").performMouseInput { click() }
		waitForIdle()

		assertNotEquals(ink, leftEdge("cancel"))
		assertNotEquals(ink, leftEdge("create"))
	}

	@Test
	fun `pressing a button draws the ripple`() = runComposeUiTest {
		showButtons()
		waitForIdle()
		val before = pixelAt("cancel", 0.5f)

		onNodeWithTag("cancel").performMouseInput {
			moveTo(center)
			press()
		}
		mainClock.advanceTimeBy(300)
		waitForIdle()

		assertNotEquals(before, pixelAt("cancel", 0.5f))
	}

	@Test
	fun `hovering a button highlights it`() = runComposeUiTest {
		showButtons()
		waitForIdle()
		val before = pixelAt("cancel", 0.5f)

		hover("cancel")

		assertNotEquals(before, pixelAt("cancel", 0.5f))
	}

	// The desktop project window puts no Surface around the rail or page headers.
	private fun ComposeUiTest.showDarkRailAndIconButton() = setContent {
		AppTheme(globalSettingsPreview, useDarkTheme = true) {
			Row(Modifier.background(MaterialTheme.colorScheme.background)) {
				HdNavRail(
					destinations = listOf(
						HdNavRailDestination("home", Icons.Default.Home, "Home", "HOME"),
						HdNavRailDestination("other", Icons.Default.Home, "Other", "OTHR"),
					),
					selectedId = "home",
					onSelect = {},
					expanded = false,
					onToggleExpanded = {},
					modifier = Modifier.height(400.dp),
					itemTestTag = { "rail-$it" },
				)
				IconButton(onClick = {}, modifier = Modifier.testTag("icon")) {
					Icon(Icons.Default.Home, contentDescription = null)
				}
			}
		}
	}

	/** Samples near the corner, clear of the glyph. */
	private fun ComposeUiTest.assertHoverTints(tag: String) {
		showDarkRailAndIconButton()
		val before = pixelAt(tag, 0.25f)
		hover(tag)
		val after = pixelAt(tag, 0.25f)
		val change = abs(after.red - before.red) + abs(after.green - before.green) + abs(after.blue - before.blue)
		assertTrue(change > MinVisibleHoverChange, "hover changed the pixel by $change")
	}

	@Test
	fun `hovering an unselected rail item tints it on the dark theme`() = runComposeUiTest {
		assertHoverTints("rail-other")
	}

	@Test
	fun `hovering an icon button tints it on the dark theme`() = runComposeUiTest {
		assertHoverTints("icon")
	}

	private fun ComposeUiTest.hover(tag: String) {
		onNodeWithTag(tag).performMouseInput { moveTo(center) }
		mainClock.advanceTimeBy(300)
		waitForIdle()
	}

	/** The pixel at [fraction] of the node's width and height. */
	private fun SemanticsNodeInteractionsProvider.pixelAt(tag: String, fraction: Float): Color {
		val pixels = onNodeWithTag(tag).captureToImage().toPixelMap()
		return pixels[(pixels.width * fraction).toInt(), (pixels.height * fraction).toInt()]
	}

	@Test
	fun `a project colour theme keeps the focus frame`() = runComposeUiTest {
		var indication: Any? = null
		setContent {
			AppTheme(globalSettingsPreview, useDarkTheme = false) {
				ProjectThemeOverride(ProjectTheme(primary = "#FF112233", secondary = "#FFAABBCC")) {
					indication = LocalIndication.current
				}
			}
		}
		waitForIdle()

		assertIs<HdIndication>(indication)
	}
}
