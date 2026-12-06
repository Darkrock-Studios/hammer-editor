package com.darkrockstudios.apps.hammer.common.preview

import com.arkivanov.decompose.value.MutableValue
import com.darkrockstudios.apps.hammer.common.components.images.ImageInsert

/** An [ImageInsert] without a gallery: every pick chooses [pickedImageId]. */
internal class FakeImageInsert(private val pickedImageId: Int? = null) : ImageInsert {
	override val state = MutableValue(ImageInsert.State())

	override fun pick() {
		state.value = ImageInsert.State(pickedImageId)
	}

	override fun clearPending() {
		state.value = ImageInsert.State()
	}
}
