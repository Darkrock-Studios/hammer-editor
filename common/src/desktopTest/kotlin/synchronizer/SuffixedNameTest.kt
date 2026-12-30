package synchronizer

import com.darkrockstudios.apps.hammer.base.validate.MAX_PROJECT_NAME_LENGTH
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.suffixedName
import kotlin.test.Test
import kotlin.test.assertEquals

class SuffixedNameTest {
	@Test
	fun `a short name keeps its whole text`() {
		assertEquals("Foo (2)", suffixedName("Foo", 2))
	}

	@Test
	fun `a name at the length limit is cut so the suffix fits`() {
		val name = "a".repeat(MAX_PROJECT_NAME_LENGTH)

		val suffixed = suffixedName(name, 12)

		assertEquals(MAX_PROJECT_NAME_LENGTH, suffixed.length)
		assertEquals("a".repeat(MAX_PROJECT_NAME_LENGTH - 5) + " (12)", suffixed)
	}

	@Test
	fun `a cut that ends in a space drops the space`() {
		val name = "a".repeat(MAX_PROJECT_NAME_LENGTH - 5) + " bcd"

		assertEquals("a".repeat(MAX_PROJECT_NAME_LENGTH - 5) + " (2)", suffixedName(name, 2))
	}

	@Test
	fun `a cut never splits a surrogate pair`() {
		val kept = "a".repeat(MAX_PROJECT_NAME_LENGTH - 5)

		assertEquals("$kept (2)", suffixedName(kept + "\uD801\uDC00", 2))
	}
}
