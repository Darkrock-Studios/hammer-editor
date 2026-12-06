package com.darkrockstudios.apps.hammer.common.projectselection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.darkrockstudios.apps.hammer.Res
import com.darkrockstudios.apps.hammer.common.components.projectselection.ProjectData
import com.darkrockstudios.apps.hammer.common.compose.AnimatedDialog
import com.darkrockstudios.apps.hammer.common.compose.FormDialogScaffold
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdMetaText
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.unreadable_projects_body
import com.darkrockstudios.apps.hammer.unreadable_projects_close_button
import com.darkrockstudios.apps.hammer.unreadable_projects_cloud_hint
import com.darkrockstudios.apps.hammer.unreadable_projects_folder
import com.darkrockstudios.apps.hammer.unreadable_projects_retry_button
import com.darkrockstudios.apps.hammer.unreadable_projects_title

@Composable
fun UnreadableProjectsDialog(
	projectsFolder: String,
	projects: List<ProjectData>,
	onRetry: () -> Unit,
	onClose: () -> Unit,
) {
	AnimatedDialog(
		visible = true,
		onCloseRequest = onClose,
		modifier = Modifier.fillMaxSize(),
		contentAlignment = Alignment.Center,
	) {
		UnreadableProjectsContent(
			projectsFolder = projectsFolder,
			projects = projects,
			onRetry = onRetry,
			onClose = onClose,
		)
	}
}

/** The dialog without the [AnimatedDialog] window wrapper, so a preview can render it settled. */
@Composable
fun UnreadableProjectsContent(
	projectsFolder: String,
	projects: List<ProjectData>,
	onRetry: () -> Unit,
	onClose: () -> Unit,
	modifier: Modifier = Modifier,
) {
	FormDialogScaffold(
		title = Res.string.unreadable_projects_title.get(),
		confirmLabel = Res.string.unreadable_projects_retry_button.get(),
		cancelLabel = Res.string.unreadable_projects_close_button.get(),
		onConfirm = onRetry,
		onCancel = onClose,
		modifier = modifier,
	) {
		// One scroll for the whole body, so the folder and the hint stay reachable in a short window.
		Column(
			modifier = Modifier.verticalScroll(rememberScrollState()),
			verticalArrangement = Arrangement.spacedBy(20.dp),
		) {
			Text(
				text = Res.string.unreadable_projects_body.get(),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
			HdMetaText(text = Res.string.unreadable_projects_folder.get(projectsFolder))
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				projects.forEach { project ->
					Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
						Text(
							text = project.definition.name,
							style = MaterialTheme.typography.titleSmall,
							color = MaterialTheme.colorScheme.onSurface,
						)
						project.unreadableReason?.let {
							HdMetaText(text = it, color = MaterialTheme.colorScheme.error)
						}
					}
				}
			}
			Text(
				text = Res.string.unreadable_projects_cloud_hint.get(),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
		}
	}
}
