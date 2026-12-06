package architecture

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/**
 * Kotlin/Native's regex engine makes a lookbehind holding a Unicode property class (`\p{L}`)
 * quadratic in the text's length: scanning a scene for entry names that way made saving a long
 * scene hang on iOS. Measured on iOS, `(?<![\p{L}\p{M}\p{N}_])` took 3.1 s over 8,000 characters
 * while `(?<![\w+.-])` and `(?<!/)` took 5 ms, and a lookahead with the same classes stays fast.
 *
 * So code that runs on iOS may not put a property class in a lookbehind, nor build one from an
 * interpolated `$CONSTANT`, which is how such a class can hide. Check the neighbouring character
 * in code instead, or use a lookahead.
 */
class NativeRegexLookbehindTest {

	@Test
	fun `no Unicode property class in a lookbehind in code that runs on iOS`() = assertNoViolations(
		"A lookbehind with a Unicode property class is quadratic on Kotlin/Native. Check the character " +
			"before the match in code, or use a lookahead",
		scopeOf(
			"base/src/commonMain",
			"common/src/commonMain",
			"common/src/iosMain",
			"composeUi/src/commonMain",
			"composeUi/src/iosMain",
			"operations/src/commonMain",
			"plugins/wasmhost/src/commonMain",
			"plugins/wasmhost/src/iosMain",
		).files
			.flatMap { file -> lookbehinds(file.text).filter(::isSlowOnNative).map { "${modulePath(file.path)}: $it" } }
			.toSet(),
	)

	@Test
	fun `a lookbehind is read whole, across lines and around brackets and escapes`() {
		// Kotlin source as the rule reads it: a raw string may break a lookbehind across lines.
		val source = listOf(
			"val multiline = Regex(\"\"\"(?<![",
			"\\p{L}])Bob\"\"\")",
			"val bracketed = Regex(\"\"\"(?<![)(\\]]\\p{N})Bob\"\"\")",
			"val named = Regex(\"\"\"(?<name>\\p{L})\"\"\")",
			"val ahead = Regex(\"\"\"Bob(?![\\p{L}])\"\"\")",
		).joinToString("\n")

		assertEquals(listOf("(?<![\n\\p{L}])", "(?<![)(\\]]\\p{N})"), lookbehinds(source))
		assertEquals(listOf(true, true), lookbehinds(source).map(::isSlowOnNative))
	}

	@Test
	fun `only property classes and interpolation make a lookbehind slow`() {
		assertEquals(true, isSlowOnNative("(?<!\\P{L})"))
		assertEquals(true, isSlowOnNative("(?<!\$WORD_CHAR)"))
		assertEquals(false, isSlowOnNative("(?<![\\w+.-])"))
		assertEquals(false, isSlowOnNative("(?<!/)"))
	}

	/** [path] from its module's directory on, e.g. `common/src/commonMain/...`. */
	private fun modulePath(path: String): String {
		val srcAt = path.lastIndexOf("/src/")
		return path.substring(path.lastIndexOf('/', srcAt - 1) + 1)
	}

	private fun isSlowOnNative(lookbehind: String): Boolean =
		"\\p{" in lookbehind || "\\P{" in lookbehind || '$' in lookbehind

	/** The text of every `(?<!...)` and `(?<=...)` group in [source], brackets and escapes respected. */
	private fun lookbehinds(source: String): List<String> {
		val found = mutableListOf<String>()
		var start = source.indexOf("(?<")
		while (start >= 0) {
			val kind = source.getOrNull(start + 3)
			if (kind == '!' || kind == '=') {
				val end = groupEnd(source, start + 4)
				found += source.substring(start, end)
			}
			start = source.indexOf("(?<", start + 3)
		}
		return found
	}

	/** The index just past the `)` that closes a group whose body starts at [from], or the source's end. */
	private fun groupEnd(source: String, from: Int): Int {
		var depth = 1
		var inClass = false
		var i = from
		while (i < source.length) {
			when {
				source[i] == '\\' -> i++
				inClass -> if (source[i] == ']') inClass = false
				source[i] == '[' -> inClass = true
				source[i] == '(' -> depth++
				source[i] == ')' -> if (--depth == 0) return i + 1
			}
			i++
		}
		return i
	}
}
