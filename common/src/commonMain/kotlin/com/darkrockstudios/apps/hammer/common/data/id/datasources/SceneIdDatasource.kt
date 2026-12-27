package com.darkrockstudios.apps.hammer.common.data.id.datasources

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.SceneDatasource
import com.darkrockstudios.apps.hammer.common.data.sceneeditorrepository.listScenePathsRecursively
import com.darkrockstudios.apps.hammer.common.fileio.okio.toOkioPath
import okio.FileSystem

class SceneIdDatasource(
	private val fileSystem: FileSystem
) : IdDatasource {
	override fun findIds(projectDef: ProjectDef): Set<Int> {
		val sceneDir = SceneDatasource.getSceneDirectory(projectDef, fileSystem).toOkioPath()

		val regularIds = fileSystem.listScenePathsRecursively(sceneDir)
			.map { path -> SceneDatasource.getSceneIdFromFilename(path.name) }
			.toSet()

		val archivedDir = SceneDatasource.getArchivedDirectory(projectDef, fileSystem).toOkioPath()
		val archivedIds = if (fileSystem.exists(archivedDir)) {
			fileSystem.list(archivedDir)
				.filter { SceneDatasource.validateArchivedSceneFilename(it.name) }
				.map { SceneDatasource.getSceneIdFromFilename(it.name) }
				.toSet()
		} else {
			emptySet()
		}

		return regularIds + archivedIds
	}
}