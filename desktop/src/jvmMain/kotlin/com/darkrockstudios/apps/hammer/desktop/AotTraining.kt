package com.darkrockstudios.apps.hammer.desktop

import com.darkrockstudios.apps.hammer.common.components.projectroot.ProjectDeepLink
import com.darkrockstudios.apps.hammer.common.data.ExampleProjectRepository
import com.darkrockstudios.apps.hammer.common.data.projectsrepository.ProjectsRepository
import io.github.aakira.napier.Napier
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.koin.java.KoinJavaComponent.getKoin

/** One of each kind in the example project. */
private val TRAINING_STOPS = listOf(
	ProjectDeepLink.Scene(3),
	ProjectDeepLink.Note(31),
	ProjectDeepLink.EncyclopediaEntry(37),
	ProjectDeepLink.TimelineEvent(73),
)

/**
 * Walks a training run through the main screens so the cache covers their first visits as well as startup.
 * Training runs in an empty home, where the project list installs the example project. The build fails
 * without the file written at the end, since a run that crashed early still leaves a valid, near-empty cache.
 */
internal suspend fun exerciseForAotTraining(app: ApplicationState) {
	suspend fun settle() = withContext(Dispatchers.Default) { delay(5.seconds) }

	settle()
	val project = getKoin().get<ProjectsRepository>().findProject(ExampleProjectRepository.PROJECT_NAME)
	if (project == null) {
		Napier.w("AOT training: no example project to open")
		return
	}
	app.requestOpen(project)
	settle()
	TRAINING_STOPS.forEach { stop ->
		Napier.i("AOT training: $stop")
		app.requestOpen(project, stop)
		settle()
	}
	File(System.getProperty("hammer.home"), "tour-complete").createNewFile()
}
