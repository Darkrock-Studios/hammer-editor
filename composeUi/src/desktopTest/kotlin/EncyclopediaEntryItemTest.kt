import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.components.encyclopedia.BrowseEntries
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryContent
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.image.ImageFile
import com.darkrockstudios.apps.hammer.common.data.tagindex.TagIndex
import com.darkrockstudios.apps.hammer.common.encyclopedia.EncyclopediaEntryItem
import com.darkrockstudios.apps.hammer.common.encyclopedia.EntryCardMaxHeight
import com.darkrockstudios.apps.hammer.common.encyclopedia.encyclopediaEntryTag
import com.darkrockstudios.apps.hammer.common.preview.KoinApplicationPreview
import com.darkrockstudios.apps.hammer.common.preview.fakeProjectDef
import com.darkrockstudios.apps.hammer.encyclopedia_entry_card_open
import com.darkrockstudios.apps.hammer.encyclopedia_entry_load_error
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import kotlin.test.assertTrue

/** Hands over the entry's content only once the test completes [content]. */
private class GatedBrowseEntries : BrowseEntries {
	val content = CompletableDeferred<EntryContent>()

	override val state: Value<BrowseEntries.State> = MutableValue(BrowseEntries.State(entryDefs = emptyList()))
	override val filterText: Value<String> = MutableValue("")
	override val tagIndex: Value<TagIndex> = MutableValue(TagIndex(emptyMap(), emptyMap()))
	override fun updateFilter(text: String?, type: EntryType?) {}
	override fun getFilteredEntries(): List<EntryDef> = emptyList()
	override suspend fun loadEntryContent(entryDef: EntryDef): EntryContent = content.await()
	override suspend fun loadEntryImage(entry: EntryContent): ImageFile? = null
	override fun addTagToSearch(tag: String) {}
	override fun clearFilterText() {}
}

class EncyclopediaEntryItemTest {
	@get:Rule
	val compose = createComposeRule()

	private val component = GatedBrowseEntries()
	private val openLabel = runBlocking { getString(Res.string.encyclopedia_entry_card_open) }
	private val loadError = runBlocking { getString(Res.string.encyclopedia_entry_load_error) }

	private fun entry(text: String, tags: Set<String> = emptySet()) =
		EntryContent(id = 1, name = "Entry", type = EntryType.PERSON, text = text, tags = tags)

	@OptIn(ExperimentalSharedTransitionApi::class)
	private fun show(entry: EntryContent) {
		compose.setContent {
			KoinApplicationPreview {
				Box(modifier = Modifier.requiredSize(420.dp, 900.dp)) {
					// Unbounded height, like a grid cell.
					Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
						SharedTransitionLayout {
							AnimatedVisibility(visible = true) {
								EncyclopediaEntryItem(
									entryDef = entry.toDef(fakeProjectDef()),
									component = component,
									viewEntry = {},
									sharedTransitionScope = this@SharedTransitionLayout,
									animatedVisibilityScope = this@AnimatedVisibility,
									filterByType = {},
								)
							}
						}
					}
				}
			}
		}
	}

	@Test
	fun `a long entry with many tags stops at the card's maximum height, keeping its description and footer`() {
		val entry = entry("Some words. ".repeat(2000), tags = (1..80).map { "tag$it" }.toSet())
		component.content.complete(entry)
		show(entry)
		// The footer is drawn while loading too, so wait on the description itself.
		compose.waitUntil { compose.onAllNodesWithText("Some words.", substring = true).fetchSemanticsNodes().isNotEmpty() }

		val height = compose.onNodeWithTag(encyclopediaEntryTag(1)).getUnclippedBoundsInRoot().height
		assertTrue(height <= EntryCardMaxHeight, "card is $height tall")
		compose.onNodeWithText(openLabel, ignoreCase = true).assertIsDisplayed()
		compose.onNodeWithText("Some words.", substring = true).assertIsDisplayed()
	}

	@Test
	fun `a loading entry shows no load error`() {
		show(entry("Never arrives"))
		compose.waitForIdle()

		assertTrue(compose.onAllNodesWithText(loadError).fetchSemanticsNodes().isEmpty())
	}

	@Test
	fun `an entry that fails to load says so`() {
		component.content.completeExceptionally(IOException("disk gone"))
		show(entry("Never arrives"))

		compose.waitUntil { compose.onAllNodesWithText(loadError).fetchSemanticsNodes().isNotEmpty() }
	}
}
