package com.darkrockstudios.apps.hammer.common.data.projectmetadata

import com.darkrockstudios.apps.hammer.base.ProjectId
import com.darkrockstudios.apps.hammer.base.http.readTomlOrNull
import com.darkrockstudios.apps.hammer.base.http.writeToml
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.Info
import com.darkrockstudios.apps.hammer.common.components.storyeditor.metadata.ProjectMetadata
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.fileio.HPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toHPath
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import io.github.aakira.napier.Napier
import kotlinx.serialization.Serializable
import net.peanuuutz.tomlkt.Toml
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.time.Clock

/**
 * Owns `project.toml`, the file that marks a directory as a project. It holds only regenerable
 * metadata, so any reader may heal or recreate it: losing it costs the project its identity (a
 * fresh [ProjectId]) and its sync, never its content. A rebuilt file has sync off, since it may have
 * been a shared copy whose owner was lost with it.
 */
class ProjectMetadataDatasource(
	private val fileSystem: FileSystem,
	private val toml: Toml
) {
	fun getMetadataPath(projectDir: HPath): HPath = metadataPath(projectDir).toHPath()

	private fun metadataPath(projectDir: HPath): Path = projectDir.toOkioPath() / ProjectMetadata.FILENAME

	/** The stored metadata, or null when it is missing or unreadable. Unlike [loadMetadata], never writes. */
	fun readMetadata(projectDef: ProjectDef): ProjectMetadata? {
		val path = metadataPath(projectDef.path)
		val metadata = fileSystem.readTomlOrNull<ProjectMetadata>(path, toml) { e ->
			Napier.e("Failed to load project metadata: ${path.toHPath().path}", e)
		} ?: return null
		return if (metadata.info.projectId == null) withLegacyServerId(metadata, path) else metadata
	}

	/**
	 * Does not mint: a file without a [Info.projectId] is returned without one. Use [loadProjectId]
	 * for the id. A missing or corrupt file is rebuilt; one that is there but cannot be read throws
	 * an [IOException].
	 */
	fun loadMetadata(projectDef: ProjectDef): ProjectMetadata = loadMetadata(projectDef.path)

	private fun loadMetadata(projectDir: HPath): ProjectMetadata {
		val path = metadataPath(projectDir)

		val metadata = fileSystem.readTomlOrNull<ProjectMetadata>(path, toml) { e ->
			// A file that is there but cannot be read, such as an online-only file on a cloud
			// drive, is not corrupt: rebuilding it would drop its id and sync state.
			if (e is IOException && e !is FileNotFoundException) throw e
			Napier.e("Failed to load project metadata: ${path.toHPath().path}", e)
		} ?: run {
			// Missing or corrupt (tomlkt throws beyond SerializationException): drop the
			// bad file and start fresh so migrators re-run instead of crashing the load.
			fileSystem.delete(path, false)
			val rebuilt = createMetadata(projectDir, ProjectId.randomUUID(), syncEnabled = false)
			Napier.w("Rebuilt the metadata of project '${projectDir.name}'; sync is left off for it")
			return rebuilt
		}

		return if (metadata.info.projectId == null) withLegacyServerId(metadata, path) else metadata
	}

	/**
	 * A file from before data version 4 holds the id the server assigned as `serverProjectId`, which
	 * the current model does not have. Reading it as the [Info.projectId] carries it through any save
	 * before Migration3_4 runs (the migrator's own version stamps included), which would otherwise
	 * drop it and leave a fresh id to be minted in its place.
	 */
	private fun withLegacyServerId(metadata: ProjectMetadata, path: Path): ProjectMetadata {
		val legacyId = fileSystem.readTomlOrNull<LegacyMetadata>(path, toml)?.info?.serverProjectId
			?: return metadata
		return metadata.copy(info = metadata.info.copy(projectId = legacyId))
	}

	fun saveMetadata(metadata: ProjectMetadata, projectDef: ProjectDef) = saveMetadata(metadata, projectDef.path)

	private fun saveMetadata(metadata: ProjectMetadata, projectDir: HPath) {
		fileSystem.writeToml(metadataPath(projectDir), toml, metadata, header = FILE_HEADER)
	}

	fun updateMetadata(
		projectDef: ProjectDef,
		block: (metadata: ProjectMetadata) -> ProjectMetadata
	) {
		val oldMetadata = loadMetadata(projectDef)
		val newMetadata = block(oldMetadata)
		saveMetadata(newMetadata, projectDef)
	}

	/**
	 * Writes a fresh file for a directory whose content is of unknown age. `dataVersion = 0` makes
	 * every migrator run over it; each one skips content that is already current.
	 */
	fun createMetadata(projectDef: ProjectDef, projectId: ProjectId, syncEnabled: Boolean = true): ProjectMetadata =
		createMetadata(projectDef.path, projectId, syncEnabled)

	private fun createMetadata(projectDir: HPath, projectId: ProjectId, syncEnabled: Boolean): ProjectMetadata {
		val now = Clock.System.now()
		val newMetadata = ProjectMetadata(
			info = Info(
				created = now,
				lastAccessed = now,
				dataVersion = 0,
				projectId = projectId,
				syncEnabled = syncEnabled,
			)
		)

		saveMetadata(newMetadata, projectDir)

		return newMetadata
	}

	/** The project's id, minting and saving a new one if the file has none. */
	fun loadProjectId(projectDir: HPath): ProjectId {
		val metadata = loadMetadata(projectDir)
		metadata.info.projectId?.let { return it }

		val minted = ProjectId.randomUUID()
		Napier.w("Project '${projectDir.name}' had no project id, assigned ${minted.id}")
		saveMetadata(metadata.copy(info = metadata.info.copy(projectId = minted)), projectDir)
		return minted
	}

	@Serializable
	private data class LegacyMetadata(val info: LegacyInfo = LegacyInfo())

	@Serializable
	private data class LegacyInfo(val serverProjectId: ProjectId? = null)

	companion object {
		const val FILE_HEADER =
			"# Hammer project metadata. Managed by Hammer: edits here may be overwritten or discarded."
	}
}
