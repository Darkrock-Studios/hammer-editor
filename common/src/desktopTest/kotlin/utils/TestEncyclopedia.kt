package utils

import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaDatasource
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaRepository
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryDef
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.sync.projectsync.SyncJournal
import com.darkrockstudios.apps.hammer.common.dependencyinjection.createTomlSerializer
import io.mockk.mockk
import okio.FileSystem

/** A real repository over [fileSystem], with id allocation and sync journaling stubbed out. */
fun realEncyclopediaRepository(projectDef: ProjectDef, fileSystem: FileSystem) = EncyclopediaRepository(
	projectDef = projectDef,
	idAllocator = mockk(relaxed = true),
	datasource = EncyclopediaDatasource(projectDef, createTomlSerializer(), fileSystem),
	syncJournal = mockk<SyncJournal>(relaxed = true),
)

suspend fun EncyclopediaRepository.createPerson(
	projectDef: ProjectDef,
	id: Int,
	name: String,
	text: String = "",
	tags: Set<String> = emptySet(),
): EntryDef = createEntry(
	name = name, type = EntryType.PERSON, text = text, tags = tags, forceId = id,
).instance!!.entry.toDef(projectDef)
