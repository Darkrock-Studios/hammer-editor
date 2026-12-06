package com.darkrockstudios.apps.hammer.common.preview.projectselection

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.darkrockstudios.apps.hammer.common.preview.PreviewScrim
import com.darkrockstudios.apps.hammer.common.preview.fakeProjectData
import com.darkrockstudios.apps.hammer.common.projectselection.UnreadableProjectsContent

@Preview(widthDp = 600, heightDp = 700)
@Composable
fun UnreadableProjectsDialogPreview() {
	PreviewScrim {
		UnreadableProjectsContent(
			projectsFolder = """C:\Users\writer\Proton Drive\My files\HammerProjects""",
			projects = listOf(
				fakeProjectData().copy(unreadableReason = "The cloud file provider is not running"),
			),
			onRetry = {},
			onClose = {},
		)
	}
}
