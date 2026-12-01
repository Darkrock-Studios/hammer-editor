package com.darkrockstudios.apps.hammer.common.components

import com.arkivanov.decompose.ComponentContext
import com.darkrockstudios.apps.hammer.common.components.images.ImageInsert
import com.darkrockstudios.apps.hammer.common.components.images.ImageInsertSession
import com.darkrockstudios.apps.hammer.common.components.images.ImagePickTarget
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.ProjectScoped
import com.darkrockstudios.apps.hammer.common.data.projectInject
import com.darkrockstudios.apps.hammer.common.data.tagindex.TagIndexService
import com.darkrockstudios.apps.hammer.common.data.tagindex.TagSuggesting
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope
import com.darkrockstudios.apps.hammer.common.spellcheck.ProjectSpellCheckService
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

abstract class ProjectComponentBase(
	val projectDef: ProjectDef,
	componentContext: ComponentContext
) : ComponentBase(componentContext), ProjectScoped, TagSuggesting {
	override val projectScope = ProjectDefScope(projectDef)

	private val tagIndexService: TagIndexService by projectInject()
	private val projectSpellCheck: ProjectSpellCheckService by projectInject()

	override fun suggestTags(prefix: String, limit: Int): List<String> =
		tagIndexService.suggest(prefix, limit).map { it.tag }

	/** Inserts images picked for [target] in this component's text; create it with the component. */
	protected fun imageInsertSession(target: ImagePickTarget): ImageInsert =
		ImageInsertSession(target, projectInject(), stateKeeper, scope, dispatcherMain)

	/** Collects whether the project's language allows spell check; call from onCreate. [onChange] runs on the main dispatcher. */
	protected fun watchSpellCheckAllowed(onChange: (Boolean) -> Unit) {
		scope.launch {
			projectSpellCheck.spellCheckAllowed.collect { allowed ->
				withContext(dispatcherMain) {
					onChange(allowed)
				}
			}
		}
	}

	/** Collects whether encyclopedia names feed the spell-check dictionary (global AND project toggles); call from onCreate. [onChange] runs on the main dispatcher. */
	protected fun watchEncyclopediaDictionaryEnabled(onChange: (Boolean) -> Unit) {
		scope.launch {
			projectSpellCheck.encyclopediaDictionaryEnabled.collect { enabled ->
				withContext(dispatcherMain) {
					onChange(enabled)
				}
			}
		}
	}
}

abstract class SavableProjectComponentBase<S : Any>(
	val projectDef: ProjectDef,
	componentContext: ComponentContext
) : SavableComponent<S>(componentContext), ProjectScoped, TagSuggesting {
	override val projectScope = ProjectDefScope(projectDef)

	private val tagIndexService: TagIndexService by projectInject()

	override fun suggestTags(prefix: String, limit: Int): List<String> =
		tagIndexService.suggest(prefix, limit).map { it.tag }
}