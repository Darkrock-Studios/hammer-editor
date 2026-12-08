import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.components.nux.ScreenTipsHost
import com.darkrockstudios.apps.hammer.common.compose.NuxTipHost
import com.darkrockstudios.apps.hammer.common.compose.designsystem.hdCoachMarkAnchor
import com.darkrockstudios.apps.hammer.common.compose.designsystem.rememberHdCoachMarkAnchors
import com.darkrockstudios.apps.hammer.common.compose.theme.AppTheme
import com.darkrockstudios.apps.hammer.common.data.globalsettings.GlobalSettings
import com.darkrockstudios.apps.hammer.common.data.nux.NuxHint
import com.darkrockstudios.apps.hammer.scene_list_tip_dismiss
import com.darkrockstudios.apps.hammer.scene_list_tip_turn_off
import com.darkrockstudios.apps.hammer.timeline_tip_switcher_title
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

class NuxTipHostTest {

	@get:Rule
	val compose = createComposeRule()

	private class RecordingTips(offered: List<NuxHint>) : ScreenTipsHost {
		override val offeredHints: Value<ImmutableList<NuxHint>> = MutableValue(persistentListOf(*offered.toTypedArray()))
		val dismissed = mutableListOf<NuxHint>()
		var turnedOff = false

		override fun dismissHint(hint: NuxHint) {
			dismissed += hint
		}

		override fun turnOffTips() {
			turnedOff = true
		}
	}

	private val switcherTitle = runBlocking { getString(Res.string.timeline_tip_switcher_title) }
	private val gotIt = runBlocking { getString(Res.string.scene_list_tip_dismiss) }
	private val turnOff = runBlocking { getString(Res.string.scene_list_tip_turn_off) }

	private fun show(tips: ScreenTipsHost, anchored: List<NuxHint>) {
		compose.setContent {
			AppTheme(settings = GlobalSettings(projectsDirectory = "/projects"), useDarkTheme = false) {
				val anchors = rememberHdCoachMarkAnchors()
				NuxTipHost(tips = tips, anchors = anchors, rootSnackbar = null, modifier = Modifier.size(400.dp, 600.dp)) {
					anchored.forEach { hint ->
						Box(Modifier.size(80.dp, 40.dp).hdCoachMarkAnchor(anchors, hint)) { Text(hint.id) }
					}
				}
			}
		}
	}

	@Test
	fun `a tip waits for an offered hint's element to be on screen`() {
		show(RecordingTips(listOf(NuxHint.TimelineSwitcher)), anchored = emptyList())

		compose.onNodeWithText(switcherTitle).assertDoesNotExist()
	}

	@Test
	fun `the first offered hint with an element is the one shown`() {
		show(
			RecordingTips(listOf(NuxHint.ProjectListNewGroup, NuxHint.TimelineSwitcher)),
			anchored = listOf(NuxHint.TimelineSwitcher),
		)

		compose.onNodeWithText(switcherTitle).assertIsDisplayed()
	}

	@Test
	fun `dismissing reports the hint that was shown`() {
		val tips = RecordingTips(listOf(NuxHint.ProjectListNewGroup, NuxHint.TimelineSwitcher))
		show(tips, anchored = listOf(NuxHint.TimelineSwitcher))

		compose.onNodeWithText(gotIt).performClick()

		assertEquals(listOf(NuxHint.TimelineSwitcher), tips.dismissed)
	}

	@Test
	fun `turning tips off asks the screen to`() {
		val tips = RecordingTips(listOf(NuxHint.TimelineSwitcher))
		show(tips, anchored = listOf(NuxHint.TimelineSwitcher))

		compose.onNodeWithText(turnOff).performClick()

		assertEquals(true, tips.turnedOff)
	}
}
