package com.darkrockstudios.apps.hammer.common.components.nux

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.value.MutableValue
import com.arkivanov.decompose.value.Value
import com.arkivanov.decompose.value.update
import com.arkivanov.essenty.instancekeeper.InstanceKeeper
import com.arkivanov.essenty.instancekeeper.retainedInstance
import com.darkrockstudios.apps.hammer.common.data.nux.NuxHint
import com.darkrockstudios.apps.hammer.common.data.nux.NuxRepository
import com.darkrockstudios.apps.hammer.common.data.nux.NuxVisit
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** What a screen's UI needs to show its coach marks. */
interface ScreenTipsHost {
	/** Coach marks the screen may show on this visit, most wanted first; the UI shows the first it can point at. */
	val offeredHints: Value<ImmutableList<NuxHint>>

	/** Marks [hint], one of [offeredHints], as seen; no other tip is offered on this visit unless tips are reset. */
	fun dismissHint(hint: NuxHint)

	fun turnOffTips()
}

/**
 * Offers one screen's [hints] (see [NuxRepository.visitHints]), at most one per visit, and only
 * while [ready] is true, for screens whose target elements are not always there.
 */
class ScreenTips internal constructor(
	private val repository: NuxRepository,
	hints: List<NuxHint>,
	private val visit: TipsVisit,
	scope: CoroutineScope,
	private val mainContext: CoroutineContext,
	ready: Flow<Boolean>,
) : ScreenTipsHost {
	private val offered = MutableValue<ImmutableList<NuxHint>>(persistentListOf())
	override val offeredHints: Value<ImmutableList<NuxHint>> = offered

	init {
		val offer = combine(repository.visitHints(hints, visit.nuxVisit), ready) { unseen, isReady ->
			if (isReady) unseen else emptyList()
		}

		scope.launch {
			offer.distinctUntilChanged().collect { unseen ->
				withContext(mainContext) {
					// Only a reset makes a dismissed hint unseen again; an update worked out before the dismissal does not.
					val dismissed = visit.dismissedHint
					if (dismissed != null && dismissed in unseen && repository.isUnseen(dismissed)) visit.dismissedHint = null
					offered.value = if (visit.dismissedHint == null) unseen.toImmutableList() else persistentListOf()
				}
			}
		}
	}

	override fun dismissHint(hint: NuxHint) {
		if (visit.dismissedHint != null || hint !in offered.value) return
		visit.dismissedHint = hint
		offered.update { persistentListOf() }
		repository.markSeen(hint)
	}

	override fun turnOffTips() {
		offered.update { persistentListOf() }
		repository.setTipsEnabled(false)
	}
}

/** One visit's tips state. [dismissedHint] blocks any other tip until a reset, so a visit shows at most one. Main thread only. */
internal class TipsVisit(val nuxVisit: NuxVisit) : InstanceKeeper.Instance {
	var dismissedHint: NuxHint? = null
}

/**
 * The tips for the screen this component backs. The visit is retained, so a configuration change
 * neither rolls again nor forgets a dismissal. Call it once per component.
 */
fun ComponentContext.screenTips(
	repository: NuxRepository,
	hints: List<NuxHint>,
	scope: CoroutineScope,
	mainContext: CoroutineContext,
	ready: Flow<Boolean> = flowOf(true),
): ScreenTips {
	val visit = retainedInstance(key = TIPS_VISIT_KEY) { TipsVisit(repository.startVisit()) }
	return ScreenTips(repository, hints, visit, scope, mainContext, ready)
}

private const val TIPS_VISIT_KEY = "ScreenTips.visit"

/** For previews and fakes: offers nothing. */
object NoScreenTips : ScreenTipsHost {
	override val offeredHints: Value<ImmutableList<NuxHint>> = MutableValue(persistentListOf())
	override fun dismissHint(hint: NuxHint) {}
	override fun turnOffTips() {}
}
