import com.darkrockstudios.apps.hammer.operations.OperationJson
import com.darkrockstudios.apps.hammer.plugins.wasmhost.ExportBlock
import com.darkrockstudios.apps.hammer.plugins.wasmhost.proseOf
import kotlinx.serialization.builtins.ListSerializer
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** The shape prose exporters, and the C kit's documentation, depend on. */
class ExportProseTest {

	private fun json(markdown: String) = OperationJson.encodeToString(ListSerializer(ExportBlock.serializer()), proseOf(markdown))

	@Test
	fun `blocks are keyed by type and spans leave out styles that are off`() {
		assertEquals("""[{"type":"paragraph","spans":[{"text":"A"}]},{"type":"blank"},{"type":"blank"},{"type":"paragraph","spans":[{"text":"B"}]}]""", json("A\n\n\nB"))
		assertEquals(
			"""[{"type":"paragraph","spans":[{"text":"She "},{"text":"ran","italic":true},{"text":"."}]},""" +
				"""{"type":"heading","level":2,"spans":[{"text":"Two"}]},{"type":"rule"},{"type":"code","code":"x = 1"}]""",
			json("She *ran*.\n\n## Two\n\n---\n\n```\nx = 1\n```"),
		)
	}

	@Test
	fun `lists, quotes, and tables`() {
		assertEquals(
			"""[{"type":"list","ordered":true,"items":[{"level":0,"ordered":true,"spans":[{"text":"One"}]},""" +
				"""{"level":1,"ordered":false,"spans":[{"text":"Two","bold":true}]}]},""" +
				"""{"type":"quote","paragraphs":[[{"text":"Said."}]]},""" +
				"""{"type":"table","header":[[{"text":"A"}],[{"text":"B"}]],"rows":[[[{"text":"1"}],[{"text":"2"}]]]}]""",
			json("1. One\n   - **Two**\n\n> Said.\n\n| A | B |\n| --- | --- |\n| 1 | 2 |"),
		)
	}

	@Test
	fun `an aligned paragraph or heading carries its alignment`() {
		assertEquals(
			"""[{"type":"heading","level":1,"spans":[{"text":"Title"}],"align":"center"},""" +
				"""{"type":"paragraph","spans":[{"text":"Right"}],"align":"right"},{"type":"paragraph","spans":[{"text":"Plain"}]}]""",
			json("<div align=\"center\">\n\n# Title\n\n</div>\n\n<div align=\"right\">\n\nRight\n\n</div>\n\nPlain"),
		)
	}

	@Test
	fun `the editor's style tags arrive as styles, and an undefined reference as its text`() {
		assertEquals(
			"""[{"type":"paragraph","spans":[{"text":"---A few weeks later---","bold":true,"italic":true}],"align":"center"},""" +
				"""{"type":"paragraph","spans":[{"text":"word1[word2]"}]}]""",
			json("<div align=\"center\">\n\n<strong><em>---A few weeks later---</em></strong>\n\n</div>\n\nword1[word2]"),
		)
	}

	@Test
	fun `a project image arrives as its current name`() {
		val prose = proseOf("![image](hammer://image/3)") { id -> if (id == 3) "Cheshire Cat" else null }
		assertEquals(
			"""[{"type":"paragraph","spans":[{"text":"Cheshire Cat"}]}]""",
			OperationJson.encodeToString(ListSerializer(ExportBlock.serializer()), prose),
		)
	}

	@Test
	fun `a project image whose file is delivered arrives as an image block`() {
		val prose = proseOf("Before.\n![image](hammer://image/3)", setOf(3)) { id -> if (id == 3) "Cheshire Cat" else null }
		assertEquals(
			"""[{"type":"paragraph","spans":[{"text":"Before."}]},{"type":"image","id":3,"name":"Cheshire Cat"}]""",
			OperationJson.encodeToString(ListSerializer(ExportBlock.serializer()), prose),
		)
	}

	@Test
	fun `a laid out image block carries its width and side`() {
		val prose = proseOf("![image](hammer://image/3?w=50&align=left)\n\n![image](hammer://image/3?align=right)", setOf(3)) { "Cat" }
		assertEquals(
			"""[{"type":"image","id":3,"name":"Cat","width":50,"align":"left"},{"type":"blank"},{"type":"image","id":3,"name":"Cat","align":"right"}]""",
			OperationJson.encodeToString(ListSerializer(ExportBlock.serializer()), prose),
		)
	}

	@Test
	fun `a project image whose file is not delivered arrives as its name`() {
		val prose = proseOf("![image](hammer://image/3)", setOf(4)) { id -> if (id == 3) "Cheshire Cat" else null }
		assertEquals(
			"""[{"type":"paragraph","spans":[{"text":"Cheshire Cat"}]}]""",
			OperationJson.encodeToString(ListSerializer(ExportBlock.serializer()), prose),
		)
	}
}
