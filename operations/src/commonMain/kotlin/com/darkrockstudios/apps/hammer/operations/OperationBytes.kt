package com.darkrockstudios.apps.hammer.operations

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.encoding.Base64

/** The side of an operation that carries raw bytes, as its [CONTENT]. */
@Serializable
enum class BytesSide {
	@SerialName("input") Input,
	@SerialName("output") Output,
}

/**
 * How an operation's [side] holds the bytes it carries as [CONTENT]. JSON front ends send and get them
 * there as base64; plugins send or get them raw, as the body after the dispatch message.
 */
sealed class OperationBytes<I, O>(val side: BytesSide) {
	/** [with] gives the input, decoded with empty content, holding the body instead. */
	class Input<I, O>(val with: (I, ByteArray) -> I) : OperationBytes<I, O>(BytesSide.Input)

	/** [of] gives the output's bytes, and [without] the output with empty content, to encode the rest. */
	class Output<I, O>(val of: (O) -> ByteArray, val without: (O) -> O) : OperationBytes<I, O>(BytesSide.Output)
}

/** An operation's JSON output, and the [body] that follows it for one whose output is bytes. */
class BodyOutput(val output: JsonElement, val body: ByteArray?)

/** The property that holds an operation's bytes in its JSON form. */
const val CONTENT = "content"

/**
 * Throws [OperationException.Kind.InvalidInput] unless [body] suits [input] for the operation [name],
 * whose bytes are on [side]: only an operation taking bytes may be sent a body, and then without
 * [CONTENT] in its JSON. Input with neither is left for decoding to refuse, as any missing field is.
 */
fun checkBody(name: String, side: BytesSide?, input: JsonElement, body: ByteArray?) {
	if (body == null) return
	if (side != BytesSide.Input) invalidInput("$name takes no bytes")
	val fields = input as? JsonObject ?: invalidInput("The input to $name must be an object")
	if (CONTENT in fields) invalidInput("$name takes its $CONTENT as base64 or as bytes after the request, not both")
}

/**
 * Runs [name] as a plugin calls it, through [dispatch], its JSON form: [body] goes in as base64 [CONTENT],
 * and for an operation whose output is bytes, [CONTENT] comes out as the body.
 */
suspend fun dispatchThroughJson(
	name: String,
	side: BytesSide?,
	input: JsonElement,
	body: ByteArray?,
	dispatch: suspend (String, JsonElement) -> JsonElement,
): BodyOutput {
	checkBody(name, side, input, body)
	val json = if (body == null) input else JsonObject((input as JsonObject) + (CONTENT to JsonPrimitive(Base64.encode(body))))
	val output = dispatch(name, json)
	if (side != BytesSide.Output) return BodyOutput(output, null)
	val fields = output as? JsonObject
	val content = (fields?.get(CONTENT) as? JsonPrimitive)?.takeIf { it.isString } ?: error("$name gave no $CONTENT")
	return BodyOutput(JsonObject(fields - CONTENT), Base64.decode(content.content))
}
