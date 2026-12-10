package plugin

import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogFilter
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogKind
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogRef
import com.darkrockstudios.apps.hammer.operations.plugin.ActionField
import com.darkrockstudios.apps.hammer.operations.plugin.ActionPage
import com.darkrockstudios.apps.hammer.operations.plugin.FieldTable
import com.darkrockstudios.apps.hammer.operations.plugin.PageTable
import com.darkrockstudios.apps.hammer.operations.plugin.PickedFile
import com.darkrockstudios.apps.hammer.operations.plugin.SettingDeclaration
import com.darkrockstudios.apps.hammer.operations.plugin.TextFormat
import com.darkrockstudios.apps.hammer.operations.plugin.defaultValues
import com.darkrockstudios.apps.hammer.operations.plugin.entityRefs
import com.darkrockstudios.apps.hammer.operations.plugin.parseSettingDeclarations
import com.darkrockstudios.apps.hammer.operations.plugin.toActionFields
import com.darkrockstudios.apps.hammer.operations.plugin.toFieldTable
import com.darkrockstudios.apps.hammer.operations.plugin.toPageTable
import com.darkrockstudios.apps.hammer.operations.plugin.toPickedFile
import com.darkrockstudios.apps.hammer.operations.plugin.withoutFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.peanuuutz.tomlkt.Toml
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class ActionFieldsTest {

	@Serializable
	private class Page(val field: List<FieldTable> = emptyList())

	private val toml = Toml { ignoreUnknownKeys = true }
	private val json = Json { ignoreUnknownKeys = true }

	private fun fromToml(text: String) = toml.decodeFromString(Page.serializer(), text.trimIndent()).field.toActionFields()

	private fun fromJson(text: String) = json.decodeFromString(Page.serializer(), text).field.toActionFields()

	@Test
	fun `a field reads the same from a TOML manifest as from a JSON page`() {
		val toml = fromToml(
			"""
			[[field]]
			key = "count"
			type = "int"
			label = "How many"
			default = 5
			min = 1
			max = 10

			[[field]]
			key = "loud"
			type = "bool"
			label = "Loud"
			default = true

			[[field]]
			key = "style"
			type = "choice"
			label = "Style"
			default = "norse"
			options = [{ value = "elvish", label = "Elvish" }, { value = "norse", label = "Norse" }]

			[[field]]
			key = "answer"
			type = "text"
			label = "Answer"
			format = "rich"
			required = true
			default = "Once, *long* ago."

			[[field]]
			key = "scene"
			type = "scenes"
			label = "Scene"
			multiple = false
			default = 4
			""",
		)
		val json = fromJson(
			"""
			{"field": [
				{"key": "count", "type": "int", "label": "How many", "default": 5, "min": 1, "max": 10},
				{"key": "loud", "type": "bool", "label": "Loud", "default": true},
				{"key": "style", "type": "choice", "label": "Style", "default": "norse",
				 "options": [{"value": "elvish", "label": "Elvish"}, {"value": "norse", "label": "Norse"}]},
				{"key": "answer", "type": "text", "label": "Answer", "format": "rich", "required": true, "default": "Once, *long* ago."},
				{"key": "scene", "type": "scenes", "label": "Scene", "multiple": false, "default": 4}
			]}
			""",
		)

		listOf(toml, json).forEach { fields ->
			assertEquals(
				listOf(JsonPrimitive(5L), JsonPrimitive(true), JsonPrimitive("norse"), JsonPrimitive("Once, *long* ago."), JsonPrimitive(4)),
				fields.map { it.default },
			)
			val answer = assertIs<ActionField.Text>(fields[3])
			assertEquals(TextFormat.Rich, answer.format)
			assertEquals(true, answer.required)
			assertIs<SettingDeclaration.Number>(assertIs<ActionField.Setting>(fields[0]).declaration)
		}
	}

	@Test
	fun `missing defaults are false, the minimum or 0, the first option, empty text, and no scenes`() {
		val fields = fromJson(
			"""
			{"field": [
				{"key": "a", "type": "bool", "label": "A"},
				{"key": "b", "type": "int", "label": "B", "min": 3},
				{"key": "c", "type": "int", "label": "C"},
				{"key": "d", "type": "choice", "label": "D", "options": [{"value": "x", "label": "X"}]},
				{"key": "e", "type": "text", "label": "E"},
				{"key": "f", "type": "scenes", "label": "F"},
				{"key": "g", "type": "scenes", "label": "G", "multiple": false},
				{"key": "h", "type": "choice", "label": "H", "default": null, "options": [{"value": "y", "label": "Y"}]}
			]}
			""",
		)
		assertEquals(
			listOf(
				JsonPrimitive(false), JsonPrimitive(3L), JsonPrimitive(0L), JsonPrimitive("x"), JsonPrimitive(""), JsonArray(emptyList()), JsonNull,
				JsonPrimitive("y"),
			),
			fields.map { it.default },
		)
		assertEquals(TextFormat.Plain, assertIs<ActionField.Text>(fields[4]).format)
	}

	@Test
	fun `fields that cannot be shown are refused`() {
		fun refused(field: String) = assertThrows<IllegalArgumentException> { fromJson("""{"field": [$field]}""") }
		refused("""{"key": "a", "type": "colour", "label": "A"}""")
		refused("""{"key": "a", "type": "string", "label": "A"}""")
		refused("""{"key": "a", "type": "text", "label": "A", "format": "html"}""")
		refused("""{"key": "a", "type": "text", "label": "A", "default": 3}""")
		refused("""{"key": "a", "type": "int", "label": "A", "default": 20, "max": 10}""")
		refused("""{"key": "a", "type": "choice", "label": "A"}""")
		refused("""{"key": "a", "type": "choice", "label": "A", "default": "z", "options": [{"value": "x", "label": "X"}]}""")
		refused("""{"key": "a", "type": "scenes", "label": "A", "default": ["one"]}""")
		refused("""{"key": "a", "type": "scenes", "label": "A", "default": 3}""")
		refused("""{"key": "a", "type": "scenes", "label": "A", "multiple": false, "default": [3]}""")
		refused("""{"key": "a", "type": "int", "label": "A", "default": 3.5}""")
		refused("""{"key": "a", "type": "int", "label": "A", "default": 3.0}""")
		refused("""{"key": "a", "type": "int", "label": "A", "default": 1e20}""")
		refused("""{"key": "a", "type": "int", "label": "A", "default": "3"}""")
		refused("""{"key": "a", "type": "bool", "label": "A", "default": "true"}""")
		refused("""{"key": "a", "type": "choice", "label": "A", "default": 1, "options": [{"value": "1", "label": "One"}]}""")
		assertThrows<IllegalArgumentException> { fromToml("[[field]]\nkey = \"a\"\ntype = \"int\"\nlabel = \"A\"\ndefault = 3.0") }
		refused("""{"key": "a", "type": "markdown"}""")
		refused("""{"key": "a", "type": "markdown", "markdown": "  "}""")
		refused("""{"key": "a", "type": "text", "label": "A", "on_change": true}""")
		refused("""{"key": "a", "type": "int", "label": "A", "on_change": true}""")
		refused("""{"key": "a", "type": "file", "label": "A", "on_change": true}""")
		refused("""{"key": "a", "type": "markdown", "markdown": "x", "on_change": true}""")
		refused("""{"key": "a", "type": "bool"}""")
		refused("""{"key": "", "type": "bool", "label": "A"}""")
		refused("""{"key": "a", "type": "bool", "label": "A"}, {"key": "a", "type": "text", "label": "B"}""")
	}

	@Test
	fun `an entity field reads the same from a TOML manifest as from a JSON page`() {
		val toml = fromToml(
			"""
			[[field]]
			key = "a"
			type = "entity"
			label = "First character"
			kinds = ["entry"]
			entry_types = ["person"]
			tags = ["pov"]
			required = true
			default = { kind = "entry", id = 12 }

			[[field]]
			key = "b"
			type = "entity"
			label = "Where"
			kinds = ["scene", "event"]
			multiple = true
			default = [{ kind = "scene", id = 3 }, { kind = "event", id = 4 }]
			""",
		)
		val json = fromJson(
			"""
			{"field": [
				{"key": "a", "type": "entity", "label": "First character", "kinds": ["entry"], "entry_types": ["person"], "tags": ["pov"],
				 "required": true, "default": {"kind": "entry", "id": 12}},
				{"key": "b", "type": "entity", "label": "Where", "kinds": ["scene", "event"], "multiple": true,
				 "default": [{"kind": "scene", "id": 3}, {"kind": "event", "id": 4}]}
			]}
			""",
		)

		listOf(toml, json).forEach { fields ->
			val (a, b) = fields.map { assertIs<ActionField.Entity>(it) }
			assertEquals(CatalogFilter(setOf(CatalogKind.Entry), setOf(EntryType.PERSON), setOf("pov")), a.filter)
			assertEquals(listOf(true, false), listOf(a.required, a.multiple))
			assertEquals(parsed("""{"kind": "entry", "id": 12}"""), a.default)
			assertEquals(CatalogFilter(setOf(CatalogKind.Scene, CatalogKind.Event)), b.filter)
			assertEquals(true, b.multiple)
			assertEquals(listOf(CatalogRef(CatalogKind.Scene, 3), CatalogRef(CatalogKind.Event, 4)), b.defaultRefs)
			assertEquals(parsed("""[{"kind": "scene", "id": 3}, {"kind": "event", "id": 4}]"""), b.default)
		}
	}

	@Test
	fun `an entity field takes every kind, one item, and nothing picked without saying`() {
		val (one, many) = fromJson(
			"""
			{"field": [
				{"key": "a", "type": "entity", "label": "A"},
				{"key": "b", "type": "entity", "label": "B", "multiple": true, "default": null}
			]}
			""",
		).map { assertIs<ActionField.Entity>(it) }

		assertEquals(CatalogFilter(), one.filter)
		assertEquals(CatalogKind.entries.toSet(), one.filter.kinds)
		assertEquals(listOf(false, false), listOf(one.multiple, one.required))
		assertEquals(JsonNull, one.default)
		assertEquals(JsonArray(emptyList()), many.default)
	}

	@Test
	fun `entity fields that cannot be shown are refused`() {
		fun refused(extra: String) = assertThrows<IllegalArgumentException> {
			fromJson("""{"field": [{"key": "a", "type": "entity", "label": "A", $extra}]}""")
		}
		refused(""""kinds": ["chapter"]""")
		refused(""""kinds": ["timeline"]""")
		refused(""""kinds": []""")
		refused(""""entry_types": ["monster"]""")
		refused(""""kinds": ["scene"], "entry_types": ["person"]""")
		refused(""""tags": [" "]""")
		refused(""""default": [{"kind": "entry", "id": 1}]""")
		refused(""""multiple": true, "default": {"kind": "entry", "id": 1}""")
		refused(""""default": 12""")
		refused(""""default": {"kind": "entry"}""")
		refused(""""default": {"kind": "entry", "id": "12"}""")
		refused(""""default": {"kind": "entry", "id": 1.5}""")
		refused(""""default": {"kind": "chapter", "id": 1}""")
		refused(""""multiple": true, "default": [{"kind": "entry", "id": 1}, 2]""")
	}

	@Test
	fun `an entity field is written back as a plugin would declare it`() {
		val field = ActionField.Entity(
			key = "a",
			label = "Who",
			hint = "Anyone",
			filter = CatalogFilter(setOf(CatalogKind.Entry, CatalogKind.Note), setOf(EntryType.PLACE), setOf("pov")),
			multiple = true,
			required = true,
			defaultRefs = listOf(CatalogRef(CatalogKind.Note, 2)),
		)
		val text = json.encodeToString(PageTable.serializer(), ActionPage(fields = listOf(field)).toPageTable())
		val back = assertIs<ActionField.Entity>(json.decodeFromString(PageTable.serializer(), text).toActionPage().fields.single())

		assertEquals(listOf(field.key, field.label, field.hint, field.multiple, field.required), listOf(back.key, back.label, back.hint, back.multiple, back.required))
		assertEquals(field.filter, back.filter)
		assertEquals(field.defaultRefs, back.defaultRefs)
	}

	@Test
	fun `an entity value is read leniently, passing over what is not an item`() {
		assertEquals(
			listOf(CatalogRef(CatalogKind.Entry, 1), CatalogRef(CatalogKind.Scene, 2)),
			entityRefs(parsed("""[{"kind": "entry", "id": 1}, {"kind": "entry", "id": 1}, 3, {"kind": "scene", "id": 2}, {"kind": "x", "id": 4}]""")),
		)
		assertEquals(listOf(CatalogRef(CatalogKind.Event, 5)), entityRefs(parsed("""{"kind": "event", "id": 5}""")))
		assertEquals(emptyList(), entityRefs(JsonNull))
		assertEquals(emptyList(), entityRefs(null))
	}

	private fun parsed(text: String) = json.parseToJsonElement(text)

	@Test
	fun `a file field reads the same from a TOML manifest as from a JSON page`() {
		val toml = fromToml(
			"""
			[[field]]
			key = "book"
			type = "file"
			label = "Book"
			hint = "A zip or markdown file"
			extensions = ["zip", "md"]
			max_mib = 32
			required = true

			[[field]]
			key = "any"
			type = "file"
			label = "Anything"
			""",
		)
		val json = fromJson(
			"""
			{"field": [
				{"key": "book", "type": "file", "label": "Book", "hint": "A zip or markdown file", "extensions": ["zip", "md"], "max_mib": 32,
				 "required": true},
				{"key": "any", "type": "file", "label": "Anything", "default": null}
			]}
			""",
		)

		listOf(toml, json).forEach { fields ->
			val (book, any) = fields.map { assertIs<ActionField.File>(it) }
			assertEquals(ActionField.File("book", "Book", "A zip or markdown file", setOf("zip", "md"), maxMib = 32, required = true), book)
			assertEquals(32L * 1024 * 1024, book.maxBytes)
			assertEquals(ActionField.File("any", "Anything", maxMib = 8), any)
			assertEquals(JsonNull, any.default)
			assertEquals(listOf(true, false), listOf(any.takes("exe"), book.takes("exe")))
		}
	}

	@Test
	fun `file fields that cannot be shown are refused`() {
		fun refused(extra: String) = assertThrows<IllegalArgumentException> {
			fromJson("""{"field": [{"key": "a", "type": "file", "label": "A", $extra}]}""")
		}
		refused(""""default": {"name": "a.zip"}""")
		refused(""""default": """"")
		refused(""""max_mib": 0""")
		refused(""""max_mib": 33""")
		refused(""""max_mib": -1""")
		refused(""""extensions": [".zip"]""")
		refused(""""extensions": ["ZIP"]""")
		refused(""""extensions": [""]""")
		refused(""""extensions": ["tar.gz"]""")
		refused(""""extensions": ["abcdefghijklmnopq"]""")
		refused(""""multiple": true""")
		val error = assertThrows<IllegalArgumentException> { fromToml("[[field]]\nkey = \"a\"\ntype = \"file\"\nlabel = \"A\"\nmax_mib = 33") }
		assertEquals("Field 'a' has max_mib 33, which must be from 1 to 32", error.message)
	}

	@Test
	fun `a file field is written back as a plugin would declare it`() {
		val field = ActionField.File("a", "Book", "Any manuscript", setOf("docx", "md"), maxMib = 16, required = true)
		val text = json.encodeToString(PageTable.serializer(), ActionPage(fields = listOf(field)).toPageTable())

		assertEquals(field, json.decodeFromString(PageTable.serializer(), text).toActionPage().fields.single())
	}

	@Test
	fun `a file value is the field's key and the file's name, extension, and size, and anything else is not one`() {
		val picked = PickedFile.of("book", "Book One.Tar.GZ", 4)
		assertEquals(parsed("""{"key": "book", "name": "Book One.Tar.GZ", "extension": "gz", "size": 4}"""), picked.toJson())
		val back = assertNotNull(picked.toJson().toPickedFile())
		assertEquals(listOf<Any>("book", "Book One.Tar.GZ", "gz", 4L), listOf(back.key, back.name, back.extension, back.size))
		assertEquals("", PickedFile.of("f", "README", 0).extension)
		assertNotNull(PickedFile.of("f", "README", 0).toJson().toPickedFile())
		assertNotNull(parsed("""{"size": 3, "extension": "md", "name": "a.md", "key": "notes", "more": [1]}""").toPickedFile())

		fun notAFile(text: String) = assertNull(parsed(text).toPickedFile(), text)
		notAFile("""null""")
		notAFile(""""a.md"""")
		notAFile("""[]""")
		notAFile("""{"key": "f", "name": "a.md", "extension": "md"}""")
		notAFile("""{"key": "f", "name": "a.md", "size": 1}""")
		notAFile("""{"key": "f", "extension": "md", "size": 1}""")
		notAFile("""{"name": "a.md", "extension": "md", "size": 1}""")
		notAFile("""{"key": "f", "name": "a.md", "extension": "md", "size": -1}""")
		notAFile("""{"key": "f", "name": "a.md", "extension": "md", "size": 1.5}""")
		notAFile("""{"key": "f", "name": "a.md", "extension": "md", "size": "1"}""")
		notAFile("""{"key": 1, "name": "a.md", "extension": "md", "size": 1}""")
		notAFile("""{"key": "f", "name": "a.zip", "extension": "md", "size": 4}""")
	}

	@Test
	fun `files are left out of values kept beyond the call`() {
		val fields = listOf(ActionField.File("book", "Book"), ActionField.Text("name", "Name"))
		val file = PickedFile.of("book", "a.md", 1).toJson()
		val values = JsonObject(mapOf("book" to file, "name" to JsonPrimitive("Mara")))

		assertEquals(JsonObject(mapOf("book" to JsonNull, "name" to JsonPrimitive("Mara"))), withoutFiles(fields, values))
		val none = JsonObject(mapOf("book" to JsonNull))
		assertSame(none, withoutFiles(fields, none))
	}

	@Test
	fun `settings still take strings, with their defaults from TOML`() {
		val settings = parseSettingDeclarations(
			"""
			[[setting]]
			key = "name"
			type = "string"
			label = "Name"
			default = "Mara"
			""".trimIndent()
		)
		assertEquals("Mara", assertIs<SettingDeclaration.Text>(settings.single()).defaultValue)
	}

	@Test
	fun `a markdown field reads the same from TOML as JSON, and takes no input`() {
		val toml = fromToml(
			"""
			[[field]]
			key = "intro"
			type = "markdown"
			markdown = "## Grammar"

			[[field]]
			key = "flag"
			type = "bool"
			label = "Flag"
			"""
		)
		val json = fromJson("""{"field": [{"key": "intro", "type": "markdown", "markdown": "## Grammar"}, {"key": "flag", "type": "bool", "label": "Flag"}]}""")

		for (fields in listOf(toml, json)) {
			val intro = assertIs<ActionField.Markdown>(fields.first())
			assertEquals("intro", intro.key)
			assertEquals("## Grammar", intro.markdown)
			assertEquals(JsonObject(mapOf("flag" to JsonPrimitive(false))), fields.defaultValues())
		}
	}

	@Test
	fun `on_change reads on bool, choice, scenes and entity, and is written back`() {
		val fields = fromJson(
			"""{"field": [
				{"key": "b", "type": "bool", "label": "B", "on_change": true},
				{"key": "c", "type": "choice", "label": "C", "on_change": true, "options": [{"value": "x", "label": "X"}]},
				{"key": "s", "type": "scenes", "label": "S", "on_change": true},
				{"key": "e", "type": "entity", "label": "E", "on_change": true},
				{"key": "plain", "type": "bool", "label": "P"},
				{"key": "intro", "type": "markdown", "markdown": "Hi"}
			]}"""
		)

		assertEquals(listOf(true, true, true, true, false, false), fields.map { it.onChange })
		val back = fields.map { it.toFieldTable() }.toActionFields()
		assertEquals(fields.map { it.onChange }, back.map { it.onChange })
		assertEquals("Hi", assertIs<ActionField.Markdown>(back.last()).markdown)
		assertThrows<IllegalArgumentException> { ActionField.Setting(SettingDeclaration.Number("n", "N", 1), onChange = true) }
	}
}
