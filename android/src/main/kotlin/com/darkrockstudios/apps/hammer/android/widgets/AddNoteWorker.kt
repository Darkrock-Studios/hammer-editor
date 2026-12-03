package com.darkrockstudios.apps.hammer.android.widgets

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.darkrockstudios.apps.hammer.common.data.notesrepository.QuickNoteCaptureUseCase
import io.github.aakira.napier.Napier
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class AddNoteWorker(
	private val context: Context,
	private val workerParams: WorkerParameters
) :
	CoroutineWorker(context, workerParams), KoinComponent {

	private val quickNoteCapture: QuickNoteCaptureUseCase by inject()

	override suspend fun doWork(): Result {
		val projectId = workerParams.inputData.getString(DATA_PROJECT_ID)
		val noteText = workerParams.inputData.getString(DATA_NOTE_TEXT)

		val projectDef = findWidgetProject(projectId)

		if (projectDef == null) {
			Napier.e("Project not found: $projectId")
			return Result.failure()
		} else if (noteText == null || noteText.isBlank()) {
			Napier.e("Note Text cannot be blank")
			return Result.failure()
		}

		mutex.withLock {
			quickNoteCapture(projectDef, noteText)
		}

		return Result.success()
	}

	companion object {
		private val mutex = Mutex()
		const val DATA_PROJECT_ID = "project-id"
		const val DATA_NOTE_TEXT = "note-text"
	}
}
