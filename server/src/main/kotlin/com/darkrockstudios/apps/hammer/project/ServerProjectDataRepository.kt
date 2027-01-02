package com.darkrockstudios.apps.hammer.project

import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.http.synchronizer.ProjectDataHasher
import com.darkrockstudios.apps.hammer.base.props.CHANGE_TIMES
import com.darkrockstudios.apps.hammer.base.props.isTomlSafeName
import com.darkrockstudios.apps.hammer.database.ProjectDao
import com.darkrockstudios.apps.hammer.database.ProjectDataDao
import com.darkrockstudios.apps.hammer.utilities.SResult
import io.ktor.util.logging.Logger
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.koin.core.component.KoinComponent
import kotlin.time.Clock

/**
 * Project data is stored the same way entity content is: an opaque blob plus a client-supplied
 * hash. What the client sent is stored as it is, so adding a field to `ProjectData` is a
 * client-only change ("Server storage is shape-agnostic" in docs/SYNCING-PROTOCOL.md). It is
 * decoded only to check it and to read the fields the server itself uses.
 */
class ServerProjectDataRepository(
	private val projectDataDao: ProjectDataDao,
	private val projectDao: ProjectDao,
	private val json: Json,
	private val clock: Clock,
	private val log: Logger,
) : KoinComponent {

	suspend fun load(
		owner: OwnerId,
		projectDef: ProjectDefinition,
	): SResult<RawProjectDataDto?> {
		val projectId = projectDao.getProjectIdOrNull(owner, projectDef.uuid)
			?: return SResult.failure(ProjectNotFound(projectDef))

		val row = projectDataDao.get(owner.id, projectId)
			?: return SResult.success(null)

		val data = parseContent(row.content, owner, projectDef)
			?: return SResult.success(null)
		return SResult.success(RawProjectDataDto(data = data, hash = row.hash))
	}

	/**
	 * The stored project-data hash, for HTTP validators: it changes with any project-data
	 * edit (including the declared language) without transferring or parsing the content.
	 * Null when the project has no data row.
	 */
	suspend fun loadDataHash(owner: OwnerId, projectDef: ProjectDefinition): String? {
		val projectId = projectDao.getProjectIdOrNull(owner, projectDef.uuid) ?: return null
		return projectDataDao.getHash(owner.id, projectId)
	}

	/**
	 * The project data hash a client may be told it matches: the default project data's hash when
	 * there is no row, and null when the project is unknown or its row can't be decoded, so a
	 * damaged row is never reported as in sync.
	 */
	suspend fun loadVerifiedDataHash(owner: OwnerId, projectDef: ProjectDefinition): String? {
		val projectId = projectDao.getProjectIdOrNull(owner, projectDef.uuid) ?: return null
		val row = projectDataDao.get(owner.id, projectId) ?: return ProjectDataHasher.hash(ProjectData())
		return row.hash.takeIf { parseContent(row.content, owner, projectDef) != null }
	}

	/** The project's declared BCP-47 language for public-page metadata; null when unset or unreadable. */
	suspend fun loadProjectLanguage(owner: OwnerId, projectDef: ProjectDefinition): String? {
		val projectId = projectDao.getProjectIdOrNull(owner, projectDef.uuid) ?: return null
		val row = projectDataDao.get(owner.id, projectId) ?: return null
		val element = try {
			json.parseToJsonElement(row.content)
		} catch (e: SerializationException) {
			return null
		}
		return decodeAsProjectData(element)?.language?.takeIf { it.isNotBlank() }
	}

	/** The project's cover Image entity id; null when unset or unreadable. */
	suspend fun loadCoverImageId(owner: OwnerId, projectDef: ProjectDefinition): Int? {
		val projectId = projectDao.getProjectIdOrNull(owner, projectDef.uuid) ?: return null
		val row = projectDataDao.get(owner.id, projectId) ?: return null
		val element = try {
			json.parseToJsonElement(row.content)
		} catch (e: SerializationException) {
			return null
		}
		return coverImageIdOf(element)
	}

	suspend fun save(
		owner: OwnerId,
		projectDef: ProjectDefinition,
		data: JsonElement,
		originalHash: String?,
		clientHash: String,
	): SResult<ProjectDataSaveResult> {
		val projectId = projectDao.getProjectIdOrNull(owner, projectDef.uuid)
			?: return SResult.failure(ProjectNotFound(projectDef))

		val existingRow = projectDataDao.get(owner.id, projectId)
		if (existingRow != null && existingRow.hash != originalHash) {
			val serverData = parseContent(existingRow.content, owner, projectDef)
				?: JsonObject(emptyMap())
			return SResult.success(
				ProjectDataSaveResult.Conflict(
					RawProjectDataConflictDto(server = serverData, serverHash = existingRow.hash),
				),
			)
		}

		// Validation only — the raw element is what gets stored, so fields this server version
		// doesn't know survive; ignoreUnknownKeys makes them pass the decode.
		val decoded = decodeAsProjectData(data)
			?: return SResult.failure(IllegalArgumentException("Payload does not decode as ProjectData"))
		// A name isn't checked: an honest user can paste any character, and the refusal would never end.
		if (decoded.boards.any { it.at !in CHANGE_TIMES || !it.id.isTomlSafeName() }) {
			return SResult.failure(IllegalArgumentException("Invalid board"))
		}
		projectDataDao.upsert(
			userId = owner.id,
			projectId = projectId,
			content = data.toString(),
			hash = clientHash,
			updatedAt = clock.now(),
		)
		return SResult.success(
			ProjectDataSaveResult.Saved(RawProjectDataDto(data = data, hash = clientHash)),
		)
	}

	/**
	 * A stored row must both parse as JSON and decode as [ProjectData] (unknown fields tolerated)
	 * or it is treated as missing — so a poisoned row heals itself via the next client upload
	 * instead of failing every device's typed decode forever.
	 */
	private fun parseContent(
		content: String,
		owner: OwnerId,
		projectDef: ProjectDefinition
	): JsonElement? {
		val element = try {
			json.parseToJsonElement(content)
		} catch (e: SerializationException) {
			log.warn(
				"Malformed project_data row for user=${owner.id} project=${projectDef.name}; treating as missing",
				e,
			)
			null
		} ?: return null

		if (decodeAsProjectData(element) == null) {
			log.warn("Undecodable project_data row for user=${owner.id} project=${projectDef.name}; treating as missing")
			return null
		}
		return element
	}

	private fun decodeAsProjectData(data: JsonElement): ProjectData? {
		return try {
			json.decodeFromJsonElement(ProjectData.serializer(), data)
		} catch (e: SerializationException) {
			null
		} catch (e: IllegalArgumentException) {
			null
		}
	}

	internal companion object {
		/** Reads only `coverImageId`: null unless it is a JSON integer, whatever the rest holds. */
		fun coverImageIdOf(data: JsonElement): Int? {
			val field = (data as? JsonObject)?.get(ProjectData::coverImageId.name) as? JsonPrimitive ?: return null
			return if (field.isString) null else field.intOrNull
		}
	}
}

sealed class ProjectDataSaveResult {
	data class Saved(val dto: RawProjectDataDto) : ProjectDataSaveResult()
	data class Conflict(val conflict: RawProjectDataConflictDto) : ProjectDataSaveResult()
}
