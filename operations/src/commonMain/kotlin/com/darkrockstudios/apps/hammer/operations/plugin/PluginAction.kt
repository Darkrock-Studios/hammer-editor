package com.darkrockstudios.apps.hammer.operations.plugin

import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogFilter
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogKind
import com.darkrockstudios.apps.hammer.common.data.entitycatalog.CatalogRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** The screens an action can be run from, each passing the item it shows. */
enum class ActionPlace(val id: String) {
	Project("project"),
	Scene("scene"),
	Note("note"),
	Entry("entry"),
	Event("event");

	companion object {
		fun of(id: String): ActionPlace? = entries.firstOrNull { it.id == id }
	}
}

/** One input on an action's page. Its value in [ActionCall.input] is keyed by [key]. */
sealed interface ActionField {
	val key: String
	val label: String
	val hint: String?

	/** The value the field starts with on its page. */
	val default: JsonElement

	/** Whether a change to its value calls the action, with [ActionCall.changed] set to [key]. */
	val onChange: Boolean get() = false

	/** A `bool`, `int`, or `choice`, rendered and checked as a setting of the same type is. Only a `bool` or `choice` may set [onChange]. */
	class Setting(val declaration: SettingDeclaration, override val onChange: Boolean = false) : ActionField {
		init {
			require(!onChange || declaration is SettingDeclaration.Toggle || declaration is SettingDeclaration.Choice) {
				"Field '${declaration.key}' cannot have on_change"
			}
		}

		override val key get() = declaration.key
		override val label get() = declaration.label
		override val hint get() = declaration.hint
		override val default: JsonElement get() = declaration.default
	}

	/** Text in an editor [format] picks; the value is markdown for the rich formats. Unless [required], blank is allowed. */
	class Text(
		override val key: String,
		override val label: String,
		override val hint: String? = null,
		val format: TextFormat = TextFormat.Plain,
		/** Only for [TextFormat.Plain]. */
		val multiline: Boolean = false,
		val required: Boolean = false,
		val defaultValue: String = "",
	) : ActionField {
		override val default: JsonElement get() = JsonPrimitive(defaultValue)
	}

	/**
	 * Scenes picked from the project's tree: a list of scene ids when [multiple], otherwise one id or
	 * null. An empty pick is allowed unless [required].
	 */
	data class Scenes(
		override val key: String,
		override val label: String,
		override val hint: String? = null,
		val multiple: Boolean = true,
		val required: Boolean = false,
		/** The ids picked to begin with. */
		val defaultIds: List<Int> = emptyList(),
		override val onChange: Boolean = false,
	) : ActionField {
		override val default: JsonElement
			get() = if (multiple) JsonArray(defaultIds.map(::JsonPrimitive)) else defaultIds.firstOrNull()?.let(::JsonPrimitive) ?: JsonNull
	}

	/**
	 * Items of the project picked by name: a list of `{"kind", "id"}` when [multiple], otherwise one or
	 * null. Only items [filter] accepts may be picked. An empty pick is allowed unless [required].
	 */
	data class Entity(
		override val key: String,
		override val label: String,
		override val hint: String? = null,
		val filter: CatalogFilter = CatalogFilter(),
		val multiple: Boolean = false,
		val required: Boolean = false,
		/** The items picked to begin with. */
		val defaultRefs: List<CatalogRef> = emptyList(),
		override val onChange: Boolean = false,
	) : ActionField {
		override val default: JsonElement get() = valueOf(defaultRefs)

		/** The value holding [refs]: all of them when [multiple], otherwise the first. */
		fun valueOf(refs: List<CatalogRef>): JsonElement =
			if (multiple) JsonArray(refs.map { it.toJson() }) else refs.firstOrNull()?.toJson() ?: JsonNull
	}

	/**
	 * A file picked from the device: null until one is, then a [PickedFile] as JSON. The plugin reads its
	 * bytes through `action.file` during the call. Only a file of at most [maxMib] MiB, and of one of
	 * [extensions] when there are any, is taken. Nothing picked is allowed unless [required]. A kept run
	 * never stores the file.
	 */
	data class File(
		override val key: String,
		override val label: String,
		override val hint: String? = null,
		/** Lowercase, without the dot; any file when empty. */
		val extensions: Set<String> = emptySet(),
		val maxMib: Int = DEFAULT_MAX_MIB,
		val required: Boolean = false,
	) : ActionField {
		override val default: JsonElement get() = JsonNull

		val maxBytes: Long get() = maxMib * BYTES_PER_MIB

		/** Whether a file named with [extension], as [fileExtension] gives it, may be picked. */
		fun takes(extension: String): Boolean = extensions.isEmpty() || extension in extensions

		companion object {
			const val DEFAULT_MAX_MIB = 8
			const val MAX_MIB = 32
			const val BYTES_PER_MIB = 1024L * 1024

			/** What a declared extension may be. */
			val EXTENSION = Regex("[a-z0-9]{1,16}")
		}
	}

	/** Text shown among the fields, taking no input. */
	class Markdown(override val key: String, val markdown: String) : ActionField {
		override val label: String get() = ""
		override val hint: String? get() = null
		override val default: JsonElement get() = JsonNull
	}
}

/** Whether the field has a value in [ActionCall.input]. */
val ActionField.takesInput: Boolean get() = this !is ActionField.Markdown

/** The fields' starting values, by key, for those that take input. */
fun List<ActionField>.defaultValues(): JsonObject = JsonObject(filter { it.takesInput }.associate { it.key to it.default })

/** A file field's value: the field's [key], the file's [name] without its directory, its [extension], and its [size] in bytes. */
class PickedFile(val key: String, val name: String, val extension: String, val size: Long) {
	fun toJson(): JsonObject = JsonObject(
		mapOf(
			FILE_KEY to JsonPrimitive(key),
			FILE_NAME to JsonPrimitive(name),
			FILE_EXTENSION to JsonPrimitive(extension),
			FILE_SIZE to JsonPrimitive(size),
		)
	)

	companion object {
		/** A file named [name] of [size] bytes, picked for the field [key]. */
		fun of(key: String, name: String, size: Long) = PickedFile(key, name, fileExtension(name), size)
	}
}

/** Lowercase, after the last dot in [name]; empty when there is none. */
fun fileExtension(name: String): String = name.substringAfterLast('.', missingDelimiterValue = "").lowercase()

/**
 * The file a file field's value holds, or null when it is not one: every key present with its type,
 * and the extension the name gives.
 */
fun JsonElement.toPickedFile(): PickedFile? {
	val file = this as? JsonObject ?: return null
	val key = (file[FILE_KEY] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
	val name = (file[FILE_NAME] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
	val extension = (file[FILE_EXTENSION] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
	val size = (file[FILE_SIZE] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 } ?: return null
	if (extension != fileExtension(name)) return null
	return PickedFile(key, name, extension, size)
}

/** [values] with each of [fields]' files left out, as null, for what is kept beyond the call. */
fun withoutFiles(fields: List<ActionField>, values: JsonObject): JsonObject {
	val files = fields.filter { it is ActionField.File && values[it.key] != null && values[it.key] != JsonNull }
	if (files.isEmpty()) return values
	return JsonObject(values + files.associate { it.key to JsonNull })
}

private const val FILE_KEY = "key"
private const val FILE_NAME = "name"
private const val FILE_EXTENSION = "extension"
private const val FILE_SIZE = "size"

/** An entity field's value for one item, as plugins are sent it. */
fun CatalogRef.toJson(): JsonObject = JsonObject(mapOf(ENTITY_KIND to JsonPrimitive(kind.id), ENTITY_ID to JsonPrimitive(id)))

/** The item this names if it is `{"kind", "id"}` with a known kind, otherwise null. */
fun JsonElement.toCatalogRef(): CatalogRef? {
	val ref = this as? JsonObject ?: return null
	val kind = (ref[ENTITY_KIND] as? JsonPrimitive)?.takeIf { it.isString }?.let { CatalogKind.of(it.content) } ?: return null
	val id = (ref[ENTITY_ID] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
	return CatalogRef(kind, id)
}

/** The items an entity field's [value] names: a list, one, or none. What is not an item is passed over. */
fun entityRefs(value: JsonElement?): List<CatalogRef> = when (value) {
	is JsonArray -> value.mapNotNull { it.toCatalogRef() }.distinct()
	is JsonObject -> listOfNotNull(value.toCatalogRef())
	else -> emptyList()
}

private const val ENTITY_KIND = "kind"
private const val ENTITY_ID = "id"

/** The editor a [ActionField.Text] is shown in. */
enum class TextFormat(val id: String) {
	Plain("plain"),

	/** The scene editor's, with its format bar. */
	Rich("rich"),

	/** The rich editor with the extended format bar: highlight, task lists, and tables. */
	RichExtended("rich-extended");

	companion object {
		fun of(id: String): TextFormat? = entries.firstOrNull { it.id == id }
	}
}

/**
 * An action a plugin adds to the menus of the screens in [places]. Its [fields] are its first page,
 * which the host shows before calling it; without any, it is called at once.
 */
class PluginAction(
	val pluginId: String,
	/** Unique within the plugin. */
	val name: String,
	val label: String,
	val places: Set<ActionPlace>,
	val fields: List<ActionField>,
	/** The manifest's `keep`: whether a run should outlive its dialog being closed part way. */
	val keep: Boolean = false,
	/** The version of the plugin, which a kept run is resumed only by. */
	val pluginVersion: String? = null,
	/** The largest file the plugin can read through `action.file` on this device; null when only its fields limit it. */
	val maxFileBytes: Long? = null,
	/** Runs off the main thread. */
	val run: suspend (ActionCall) -> ActionReply,
)

/**
 * One call of an action: on [project], from [place], about the item with [itemId] there (null on
 * the project's own screen). [input] holds the values of the page the user was on, [button] the id
 * of the button they pressed there (null on the first call), and [state] the state of that page.
 */
class ActionCall(
	val project: String,
	val place: ActionPlace,
	val itemId: Int?,
	val input: JsonObject,
	val button: String? = null,
	/** Handed back untouched from the last page; null on the first call. */
	val state: JsonElement? = null,
	/** Reserved for fields that call the action when they change; always null. */
	val changed: String? = null,
	/** True on the first call after a kept run was restored. */
	val resumed: Boolean = false,
	/** Called as the plugin reports progress, on the thread running it. */
	val onProgress: (ActionProgress) -> Unit = {},
	/** Checked each time the plugin reports progress; true stops it there. Cancelling the caller stops it at once. */
	val cancelled: () -> Boolean = { false },
	/** The bytes of each file picked in [input], by field key, which the plugin reads through `action.file`. */
	val files: Map<String, ByteArray> = emptyMap(),
)

/** How far an action has got: [fraction] from 0 to 1 when the plugin knows it, and a line saying what it is doing. */
class ActionProgress(val fraction: Float?, val message: String?)

/**
 * What an action returned. [errors] keeps the user on the page they were on; otherwise [open] ends
 * the run and shows an item, [page] is shown next, and with neither the run ends. A [message] is
 * shown briefly either way.
 */
class ActionReply(
	val page: ActionPage? = null,
	val message: String? = null,
	/** By field key; a key that is not a field on the page, such as "", is about the whole page. */
	val errors: Map<String, String> = emptyMap(),
	val open: ActionTarget? = null,
)

/** What an action's dialog shows: every part optional. */
class ActionPage(
	val title: String? = null,
	val markdown: String? = null,
	val fields: List<ActionField> = emptyList(),
	val buttons: List<ActionButton> = emptyList(),
	/** The plugin's own, handed back untouched with the next call from this page. */
	val state: JsonElement? = null,
) {
	/** This page with [fields] in place of its own. */
	fun withFields(fields: List<ActionField>) = ActionPage(title, markdown, fields, buttons, state)
}

/**
 * A button on an [ActionPage]: in the dialog's footer, or under the markdown when [inline], for one
 * that acts on an item in it. Unless [validate] is false, pressing it checks the page's fields first.
 */
class ActionButton(
	val id: String,
	val label: String,
	val primary: Boolean = false,
	val inline: Boolean = false,
	val validate: Boolean = true,
)

/** An item to show: the project's home, or the scene, note, entry, or event with [id]. */
class ActionTarget(val place: ActionPlace, val id: Int?)

/** Thrown out of [PluginAction.run] when [ActionCall.cancelled] stopped it. */
class ActionCancelledException : RuntimeException("Cancelled")
