package com.darkrockstudios.apps.hammer.common.compose.images

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import com.darkrockstudios.apps.hammer.common.compose.LocalCardImageProvider
import com.darkrockstudios.apps.hammer.common.compose.LocalImageNames
import com.darkrockstudios.apps.hammer.common.compose.LocalImageProvider
import com.darkrockstudios.apps.hammer.common.compose.markdown.CardImageFrame
import com.darkrockstudios.apps.hammer.common.data.ProjectDef
import com.darkrockstudios.apps.hammer.common.data.imagesrepository.ImagesService
import com.darkrockstudios.apps.hammer.common.dependencyinjection.ProjectDefScope

/**
 * Gives [content] one [HammerImageProvider] for [projectDef] and another for cards, both closed when
 * they leave composition, and the names of [projectDef]'s images as [LocalImageNames]. The card
 * provider holds at most [CARD_IMAGES_HELD] images, as it outlives the cards that show them.
 */
@Composable
fun ProvideProjectImages(projectDef: ProjectDef, content: @Composable () -> Unit) {
	val context = LocalPlatformContext.current
	val imageLoader = SingletonImageLoader.get(context)
	val imagesService = remember(projectDef) { ProjectDefScope(projectDef).scope.get<ImagesService>() }
	val provider = remember(imagesService, imageLoader, context) {
		HammerImageProvider(
			imagesService = imagesService,
			bitmapLoader = CoilImageBitmapLoader(imageLoader, context),
		)
	}
	val cardImageSize = with(LocalDensity.current) { CardImageFrame.roundToPx() }
	val cardProvider = remember(imagesService, imageLoader, context, cardImageSize) {
		HammerImageProvider(
			imagesService = imagesService,
			bitmapLoader = CoilImageBitmapLoader(imageLoader, context, maxSize = cardImageSize),
			maxEntries = CARD_IMAGES_HELD,
		)
	}
	DisposableEffect(provider) {
		onDispose { provider.close() }
	}
	DisposableEffect(cardProvider) {
		onDispose { cardProvider.close() }
	}
	val images by imagesService.imagesFlow.collectAsState(
		imagesService.imagesFlow.replayCache.firstOrNull() ?: emptyList()
	)
	val imageNames: (Int) -> String? = remember(images) { images.associate { it.id to it.name }::get }
	CompositionLocalProvider(
		LocalImageProvider provides provider,
		LocalCardImageProvider provides cardProvider,
		LocalImageNames provides imageNames,
		content = content,
	)
}

/** Enough for a screen of cards; past it the least recently shown load again when next shown. */
private const val CARD_IMAGES_HELD = 48
