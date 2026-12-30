package repositories.references

import com.darkrockstudios.apps.hammer.common.data.references.pluralEndingsFor
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class PluralEndingsTest {

	@Test
	fun `English has plural endings whatever the region`() {
		assertEquals(listOf("s", "es"), pluralEndingsFor("en"))
		assertEquals(listOf("s", "es"), pluralEndingsFor("en-GB"))
	}

	@Test
	fun `A language without a table entry has none`() {
		assertEquals(emptyList(), pluralEndingsFor("de"))
		assertEquals(emptyList(), pluralEndingsFor("ru-RU"))
	}

	@Test
	fun `An unset language has none`() {
		assertEquals(emptyList(), pluralEndingsFor(null))
		assertEquals(emptyList(), pluralEndingsFor(""))
	}
}
