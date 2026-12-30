package com.darkrockstudios.apps.hammer.integration

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.plugin.ServerPlugin
import io.ktor.server.application.call
import io.ktor.server.request.ApplicationReceivePipeline
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.toByteArray
import korlibs.io.compression.compress
import korlibs.io.compression.deflate.GZIP
import korlibs.io.compression.uncompress
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * While [active], the server acts as one from before property bags: it drops the bags and bag hashes in the
 * bodies it is sent, so it neither stores them nor lists a note for its bag, and it sends no bags.
 *
 * It still reads the `X-Entity-Bag-Hash` header of a download, which an old server ignores. That only matters for
 * a note whose own hash matches, and this server never lists one.
 */
class ServerWithoutBags : ServerPlugin {
	@Volatile
	var active = false

	override val id = "server-without-bags"

	override fun installRoutes(route: Route) {
		route.application.receivePipeline.intercept(ApplicationReceivePipeline.Before) { body ->
			if (active && body is ByteReadChannel) proceedWith(ByteReadChannel(withoutBags(body.toByteArray())))
		}
		route.application.sendPipeline.intercept(ApplicationSendPipeline.Before) { body ->
			if (active && body is ApiProjectEntity.NoteEntity) proceedWith(body.copy(props = null))
		}
	}

	private fun withoutBags(body: ByteArray): ByteArray = when (body.firstOrNull()) {
		GZIP_MAGIC -> withoutBags(body.uncompress(GZIP)).compress(GZIP)
		'{'.code.toByte() -> Json.parseToJsonElement(body.decodeToString()).withoutBags().toString().encodeToByteArray()
		else -> body
	}

	private fun JsonElement.withoutBags(): JsonElement = when (this) {
		is JsonObject -> JsonObject(filterKeys { it !in BAG_FIELDS }.mapValues { it.value.withoutBags() })
		is JsonArray -> JsonArray(map { it.withoutBags() })
		else -> this
	}

	private companion object {
		const val GZIP_MAGIC: Byte = 0x1f
		val BAG_FIELDS = setOf("props", "bagHash")
	}
}
