package com.darkrockstudios.apps.hammer.common.data.notesrepository.note

import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import net.peanuuutz.tomlkt.TomlMultilineString
import kotlin.time.Instant

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class NoteContent(
	val id: Int,
	val created: Instant,
	@TomlMultilineString
	val content: String,
	val tags: Set<String> = emptySet(),
	@EncodeDefault(EncodeDefault.Mode.NEVER)
	val props: PropertyBag = emptyMap(),
)