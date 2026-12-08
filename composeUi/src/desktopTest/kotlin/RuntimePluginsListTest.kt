import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.darkrockstudios.apps.hammer.base.PLUGINS_URL
import com.darkrockstudios.apps.hammer.common.projectselection.settings.GET_PLUGINS_TAG
import com.darkrockstudios.apps.hammer.common.projectselection.settings.RuntimePluginsList
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

class RuntimePluginsListTest : BaseTest() {

	@get:Rule
	val compose = createComposeRule()

	private val opened = mutableListOf<String>()
	private val uriHandler = object : UriHandler {
		override fun openUri(uri: String) {
			opened += uri
		}
	}

	private fun show(installed: List<com.darkrockstudios.apps.hammer.plugins.wasmhost.InstalledPlugin>) {
		compose.setContent {
			CompositionLocalProvider(LocalUriHandler provides uriHandler) {
				Column {
					RuntimePluginsList(
						installed = installed,
						failure = null,
						hasSettings = { false },
						onEnabledChange = { _, _ -> },
						onDetails = {},
						onSettings = {},
						onUninstall = {},
						onInstall = {},
					)
				}
			}
		}
	}

	@Test
	fun `Get plugins opens the plugin releases page`() {
		show(emptyList())

		compose.onNodeWithTag(GET_PLUGINS_TAG).performClick()

		assertEquals(listOf(PLUGINS_URL), opened)
	}
}
