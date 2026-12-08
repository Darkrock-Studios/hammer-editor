package com.darkrockstudios.apps.hammer.common.projecthome

import com.darkrockstudios.apps.hammer.common.compose.NuxTipHost
import com.darkrockstudios.apps.hammer.common.compose.designsystem.HdCoachMarkAnchors
import com.darkrockstudios.apps.hammer.common.compose.designsystem.hdCoachMarkAnchor
import com.darkrockstudios.apps.hammer.common.compose.designsystem.rememberHdCoachMarkAnchors
import com.darkrockstudios.apps.hammer.common.data.nux.NuxHint
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.arkivanov.decompose.extensions.compose.subscribeAsState
import com.darkrockstudios.apps.hammer.*
import com.darkrockstudios.apps.hammer.base.http.projectdata.WordCountGoal
import com.darkrockstudios.apps.hammer.common.components.projecthome.ProjectHome
import com.darkrockstudios.apps.hammer.common.components.projecthome.TagBreakdown
import com.darkrockstudios.apps.hammer.common.compose.HeaderUi
import com.darkrockstudios.apps.hammer.common.compose.LocalScreenCharacteristic
import com.darkrockstudios.apps.hammer.common.compose.MpScrollBarColumn
import com.darkrockstudios.apps.hammer.common.compose.designsystem.*
import com.darkrockstudios.apps.hammer.common.compose.images.COVER_ASPECT_RATIO
import com.darkrockstudios.apps.hammer.common.compose.images.CoverThumbnail
import com.darkrockstudios.apps.hammer.common.compose.plugin.PluginActionMenuItems
import com.darkrockstudios.apps.hammer.operations.plugin.ActionPlace
import com.darkrockstudios.apps.hammer.common.compose.resources.get
import com.darkrockstudios.apps.hammer.common.compose.scrollBarOverlay
import com.darkrockstudios.apps.hammer.common.compose.theme.LocalHammerColors
import com.darkrockstudios.apps.hammer.common.compose.theme.hammerMonoFontFamily
import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.entry.EntryType
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.EntryAppearance
import com.darkrockstudios.apps.hammer.common.data.projectstatistics.WritingActivityDerived
import com.darkrockstudios.apps.hammer.base.estimatePages
import com.darkrockstudios.apps.hammer.base.estimateReadingMinutes
import com.darkrockstudios.apps.hammer.common.data.tagindex.TaggedEntityType
import com.darkrockstudios.apps.hammer.common.images.ImageViewerDialog
import com.darkrockstudios.apps.hammer.common.images.ImageViewerItem
import com.darkrockstudios.apps.hammer.common.util.formatDecimalSeparator
import com.darkrockstudios.apps.hammer.common.help.HELP_BUTTON_TAG
import com.darkrockstudios.apps.hammer.common.help.HelpDialog
import com.darkrockstudios.apps.hammer.common.help.HelpScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.random.Random
import kotlin.time.Clock
import com.darkrockstudios.apps.hammer.project_home_stat_scene_median_format
import org.jetbrains.compose.resources.pluralStringResource
import com.darkrockstudios.apps.hammer.help_button

const val PROJECT_STATS_TAG = "project-stats"
const val PROJECT_HOME_IMAGES_TAG = "project-home-images"
const val PROJECT_HOME_MENU_TAG = "project-home-menu"
const val PROJECT_HOME_COVER_TAG = "project-home-cover"

@Composable
fun ProjectStatsUi(
	modifier: Modifier,
	component: ProjectHome,
	scope: CoroutineScope,
) {
	val state by component.state.subscribeAsState()
	val isWide = LocalScreenCharacteristic.current.isWide

	val scrollState = rememberScrollState()
	val tipAnchors = rememberHdCoachMarkAnchors()
	NuxTipHost(tips = component, anchors = tipAnchors, modifier = modifier.fillMaxSize()) {
		Box(modifier = Modifier.fillMaxSize()) {
			Column(
				modifier = Modifier
					.testTag(PROJECT_STATS_TAG)
					.fillMaxSize()
					.verticalScroll(scrollState)
					.padding(horizontal = 24.dp, vertical = 16.dp),
				verticalArrangement = Arrangement.spacedBy(20.dp),
			) {
				DashboardHeader(
					state = state,
					component = component,
					tipAnchors = tipAnchors,
				)

				if (state.isLoadingStats) {
					LoadingRow()
				}

				StatsStrip(state = state, isWide = isWide)

				StructureSection(
					state = state,
					isWide = isWide,
					onShowLongestScene = component::showLongestScene,
					onShowLastEditedScene = component::showLastEditedScene,
				)

				if (state.dailyWordTotals.isNotEmpty() || state.encyclopediaEntriesByType.isNotEmpty() || state.topAppearances.isNotEmpty()) {
					InhabitantsSection(
						state = state,
						isWide = isWide,
						onShowEntry = component::showEntry,
					)
				}

				if (state.tagBreakdowns.isNotEmpty()) {
					ThemesSection(
						state = state,
						isWide = isWide,
						onTagClick = component::showGlobalSearchForTag,
					)
				}

				if (state.wordsPerAuthor.size >= 2) {
					AuthorsSection(state = state)
				} else if (state.wordsPerDevice.size >= 2) {
					DevicesSection(state = state)
				}
			}

			MpScrollBarColumn(
				modifier = scrollBarOverlay(),
				state = scrollState,
			)
		}
	}

	ExportOptionsDialog(
		visible = state.showExportDialog,
		options = state.exportOptions,
		contact = state.manuscriptContact,
		exportableScenes = state.exportableScenes,
		onOptionsChanged = component::updateExportOptions,
		onContactChanged = component::updateManuscriptContact,
		onCancel = component::cancelExportDialog,
		onConfirm = component::confirmExportDialog,
		onDismissed = component::exportDialogDismissed,
		// The platform save dialog does not block this window on desktop, so the
		// options must freeze once the picker is up or the written file's extension
		// and contents could disagree.
		working = state.isExporting || state.showExportFilePicker,
	)
	ExportDirectoryPicker(state.showExportFilePicker, component, scope)
}

@Composable
private fun DashboardHeader(
	state: ProjectHome.State,
	component: ProjectHome,
	tipAnchors: HdCoachMarkAnchors,
) {
	var viewingCover by remember { mutableStateOf(false) }
	val cover = state.coverImage
	Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
		Row(
			modifier = Modifier.fillMaxWidth(),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.SpaceBetween,
		) {
			if (cover != null) {
				CoverThumbnail(
					path = cover.path,
					version = cover.version,
					contentDescription = Res.string.project_home_cover_description.get(),
					modifier = Modifier
						.height(HeaderCoverHeight)
						.aspectRatio(COVER_ASPECT_RATIO)
						.testTag(PROJECT_HOME_COVER_TAG)
						.clickable { viewingCover = true },
				)
				Spacer(Modifier.width(12.dp))
			}
			HeaderUi(
				state.projectDef.name,
				"🏡",
				modifier = Modifier.weight(1f),
			)
			Row(verticalAlignment = Alignment.CenterVertically) {
				if (state.isStatsDirty) {
					Icon(
						Icons.Default.Warning,
						contentDescription = Res.string.project_home_stats_dirty_indicator.get(),
						tint = MaterialTheme.colorScheme.tertiary,
						modifier = Modifier.size(18.dp),
					)
					Spacer(Modifier.width(4.dp))
				}
				IconButton(
					onClick = { component.showImageGallery() },
					modifier = Modifier.testTag(PROJECT_HOME_IMAGES_TAG).hdCoachMarkAnchor(tipAnchors, NuxHint.ProjectHomeImages),
				) {
					Icon(
						Icons.Default.Image,
						contentDescription = Res.string.project_home_menu_images.get(),
						tint = MaterialTheme.colorScheme.primary,
					)
				}
				IconButton(
					onClick = { component.showProjectSettings() },
					modifier = Modifier.hdCoachMarkAnchor(tipAnchors, NuxHint.ProjectHomeSettings),
				) {
					Icon(
						Icons.Default.Settings,
						contentDescription = Res.string.project_home_action_settings_button.get(),
						tint = MaterialTheme.colorScheme.primary,
					)
				}
				ProjectHomeMenu(
					component = component,
					canSync = state.hasServer && state.syncEnabled,
					isLoadingStats = state.isLoadingStats,
					tipAnchors = tipAnchors,
				)
			}
		}
		HdMetaText(text = Res.string.project_home_stat_created.get(state.created))
	}

	if (viewingCover && cover != null) {
		ImageViewerDialog(
			items = listOf(ImageViewerItem.ofFile(cover.path, cover.version, cover.def.name)),
			initialIndex = 0,
			onDismissed = { viewingCover = false },
		)
	}
}

private val HeaderCoverHeight = 56.dp

@Composable
private fun SceneCallout(
	label: String,
	sceneName: String,
	sceneId: Int?,
	footnote: String?,
	onClick: (() -> Unit)?,
) {
	val valueStyle = MaterialTheme.typography.titleLarge
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.hdInteractiveRow(onClick = onClick),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(10.dp),
	) {
		Column(
			modifier = Modifier.weight(1f),
			verticalArrangement = Arrangement.spacedBy(4.dp),
		) {
			Row(
				modifier = Modifier.fillMaxWidth(),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.SpaceBetween,
			) {
				HdMonoLabel(
					text = label,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
				if (sceneId != null) {
					HdEntityId(prefix = "SCN", id = sceneId, padTo = 2)
				}
			}
			Text(
				text = sceneName,
				style = valueStyle,
				color = MaterialTheme.colorScheme.onSurface,
				maxLines = 2,
				overflow = TextOverflow.Ellipsis,
			)
			if (footnote != null) {
				Text(
					text = footnote,
					style = MaterialTheme.typography.bodySmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
		}
		if (onClick != null) {
			OpenArrow(style = valueStyle)
		}
	}
}

@Composable
private fun OpenArrow(style: TextStyle) {
	Text(
		text = "↗",
		fontFamily = hammerMonoFontFamily(),
		style = style,
		color = MaterialTheme.colorScheme.primary,
	)
}

@Composable
private fun LoadingRow() {
	Row(
		modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
		horizontalArrangement = Arrangement.Center,
		verticalAlignment = Alignment.CenterVertically,
	) {
		CircularProgressIndicator(
			modifier = Modifier.size(20.dp),
			strokeWidth = 2.dp,
			color = MaterialTheme.colorScheme.primary,
		)
		Spacer(Modifier.width(12.dp))
		Text(
			Res.string.project_home_loading_stats.get(),
			style = MaterialTheme.typography.bodyMedium,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
		)
	}
}

@Composable
private fun StatsStrip(state: ProjectHome.State, isWide: Boolean) {
	HdPlainSection {
		if (isWide) {
			HdResponsiveStrip(isWide = true) {
				TotalWordsBlock(state, modifier = Modifier.cell())
				ThisWeekBlock(state.writingActivity, modifier = Modifier.cell())
				StreakBlock(state.writingActivity, modifier = Modifier.cell())
			}
		} else {
			TotalWordsBlock(state, modifier = Modifier.fillMaxWidth())
			HdHairlineGrid(
				columns = 2,
				cells = listOf<@Composable () -> Unit>(
					{ ThisWeekBlock(state.writingActivity) },
					{ StreakBlock(state.writingActivity) },
				),
			)
		}
	}
}

@Composable
private fun TotalWordsBlock(state: ProjectHome.State, modifier: Modifier = Modifier) {
	HdStatBlock(
		label = Res.string.project_home_stat_total_words.get(),
		value = state.totalWords.formatDecimalSeparator(),
		subtitle = if (state.totalWords > 0) {
			Res.string.project_home_stat_reading_time.get(estimateReadingMinutes(state.totalWords)) +
				" · " + Res.string.project_home_stat_pages.get(estimatePages(state.totalWords))
		} else null,
		modifier = modifier,
	) {
		val goal = state.wordCountGoal
		if (goal != null) {
			val current = when (goal.cadence) {
				WordCountGoal.Cadence.DAY -> state.writingActivity.wordsToday
				WordCountGoal.Cadence.WEEK -> state.writingActivity.wordsThisWeek
			}
			val label = (when (goal.cadence) {
					WordCountGoal.Cadence.DAY -> Res.string.project_home_stat_daily_goal
					WordCountGoal.Cadence.WEEK -> Res.string.project_home_stat_weekly_goal
				}).get()
			Spacer(Modifier.height(4.dp))
			HdDailyGoalProgress(
				current = current,
				goal = goal.count,
				label = label,
				modifier = Modifier.fillMaxWidth(),
			)
		}
	}
}

@Composable
private fun ThisWeekBlock(activity: WritingActivityDerived, modifier: Modifier = Modifier) {
	HdStatBlock(
		label = Res.string.project_home_stat_this_week.get(),
		value = "+${activity.wordsThisWeek.formatDecimalSeparator()}",
		valueColor = MaterialTheme.colorScheme.primary,
		modifier = modifier,
	) {
		val pct = activity.weekChangePercent
		when {
			pct == null -> HdMetaText(text = Res.string.project_home_stat_week_change_new.get())
			pct == 0 -> HdMetaText(text = Res.string.project_home_stat_week_change_flat.get())
			else -> HdDeltaBadge(percent = pct.toFloat(), suffix = Res.string.project_home_stat_week_change_suffix.get())
		}
		Spacer(Modifier.height(4.dp))
		HdInlineStat(
			label = Res.string.project_home_stat_today.get(),
			value = activity.wordsToday.formatDecimalSeparator(),
		)
		HdInlineStat(
			label = Res.string.project_home_stat_daily_avg.get(),
			value = activity.dailyAverageThisWeek.formatDecimalSeparator(),
		)
	}
}

@Composable
private fun StreakBlock(activity: WritingActivityDerived, modifier: Modifier = Modifier) {
	HdStatBlock(
		label = Res.string.project_home_stat_streak.get(),
		value = Res.string.project_home_stat_streak_days.get(activity.currentStreak),
		subtitle = Res.string.project_home_stat_longest_streak.get(activity.longestStreak),
		modifier = modifier,
	) {
		Spacer(Modifier.height(4.dp))
		HdInlineStat(
			label = Res.string.project_home_stat_days_written.get(),
			value = activity.daysWritten.formatDecimalSeparator(),
		)
		val best = activity.bestDayInStreak
		if (best != null) {
			HdInlineStat(
				label = Res.string.project_home_stat_best_day.get(),
				value = Res.string.project_home_stat_best_day_value.get(
					best.date.toString(),
					best.words.formatDecimalSeparator(),
				),
			)
		}
	}
}

private data class ChapterStats(
	val items: List<HdBarChartItem>,
	val min: Int,
	val max: Int,
)

@Composable
private fun StructureSection(
	state: ProjectHome.State,
	isWide: Boolean,
	onShowLongestScene: () -> Unit,
	onShowLastEditedScene: () -> Unit,
) {
	val chapterCount = state.wordsByChapter.size
	HdHairlineSection(
		section = 1,
		title = Res.string.project_home_stat_structure_title.get(),
	) {
		val scenes: @Composable () -> Unit = {
			HdStatBlock(
				label = Res.string.project_home_stat_num_scenes.get(),
				value = state.numberOfScenes.formatDecimalSeparator(),
				subtitle = pluralStringResource(Res.plurals.project_home_stat_scenes_across_chapters, chapterCount, chapterCount),
			)
		}
		val avgPerScene: @Composable () -> Unit = {
			HdStatBlock(
				label = Res.string.project_home_stat_avg_words_per_scene.get(),
				value = state.averageWordsPerScene.formatDecimalSeparator(),
				subtitle = listOfNotNull(
					state.medianSceneWords.takeIf { it > 0 }?.let {
						Res.string.project_home_stat_scene_median_format.get(it.formatDecimalSeparator())
					},
					state.sceneWordsStdDev.takeIf { it > 0 }?.let {
						Res.string.project_home_stat_scene_spread.get(it.formatDecimalSeparator())
					},
				).joinToString(" · ").ifEmpty { null },
			)
		}
		val longestScene: @Composable () -> Unit = {
			SceneCallout(
				label = Res.string.project_home_stat_longest_scene.get(),
				sceneName = state.longestSceneName ?: Res.string.project_home_stat_longest_scene_empty.get(),
				sceneId = state.longestSceneId,
				footnote = if (state.longestSceneWords > 0)
					Res.string.project_home_stat_longest_scene_words.get(
						state.longestSceneWords.formatDecimalSeparator()
					)
				else null,
				onClick = if (state.longestSceneId != null) onShowLongestScene else null,
			)
		}
		val lastEditedScene: @Composable (String) -> Unit = { name ->
			SceneCallout(
				label = Res.string.project_home_stat_last_edited_scene.get(),
				sceneName = name,
				sceneId = state.lastEditedSceneId,
				footnote = null,
				onClick = onShowLastEditedScene,
			)
		}
		val notes: @Composable () -> Unit = {
			HdStatBlock(
				label = Res.string.project_home_stat_num_notes.get(),
				value = state.numberOfNotes.formatDecimalSeparator(),
				valueStyle = MaterialTheme.typography.displayMedium,
			)
		}
		val events: @Composable () -> Unit = {
			HdStatBlock(
				label = Res.string.project_home_stat_num_timeline_events.get(),
				value = state.numberOfTimelineEvents.formatDecimalSeparator(),
				valueStyle = MaterialTheme.typography.displayMedium,
				valueColor = MaterialTheme.colorScheme.primary,
			)
		}

		// On wide layouts, Scenes and Avg/Scene need horizontal room for
		// big display values like "1,548", while Notes and Timeline have
		// 1-2 digit values that look lonely in their own column. So Notes
		// and Timeline share the third column, stacked vertically — they
		// add up to roughly the same visual weight as a single tall tile.
		// Longest scene gets its own full-width row below since its value
		// is a name, not a number.
		if (isWide) {
			HdHairlineGrid(
				columns = 3,
				cells = listOf<@Composable () -> Unit>(
					scenes,
					avgPerScene,
					{
						Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
							notes()
							events()
						}
					},
				),
			)
		} else {
			HdHairlineGrid(
				columns = 2,
				cells = listOf<@Composable () -> Unit>(scenes, avgPerScene, notes, events),
			)
		}
		val sceneCallouts: List<@Composable () -> Unit> = buildList {
			state.lastEditedSceneName?.let { name -> add { lastEditedScene(name) } }
			add(longestScene)
		}
		HdHairlineGrid(
			columns = if (isWide && sceneCallouts.size > 1) 2 else 1,
			cells = sceneCallouts,
		)

		if (state.wordsByChapter.isNotEmpty()) {
			val chapterStats = remember(state.wordsByChapter) {
				val items = state.wordsByChapter.entries.mapIndexed { index, entry ->
					HdBarChartItem(label = (index + 1).toString(), value = entry.value)
				}
				val values = state.wordsByChapter.values
				ChapterStats(
					items = items,
					min = values.min(),
					max = values.max(),
				)
			}
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				HdSectionHeader(
					marker = "—",
					title = Res.string.project_home_stat_chapter_words.get(),
					modifier = Modifier.fillMaxWidth(),
					trailing = {
						HdMetaText(
							text = Res.string.project_home_stat_chapter_words_range.get(
								chapterStats.min.formatDecimalSeparator(),
								chapterStats.max.formatDecimalSeparator(),
							),
						)
					},
				)
				val chapterAxis = Res.string.project_home_stat_chapter_words_x_axis.get()
				val chapterTooltips = state.wordsByChapter.values.mapIndexed { index, words ->
					Res.string.project_home_stat_chapter_words_tooltip.get(
						"$chapterAxis ${index + 1}",
						words.formatDecimalSeparator(),
					)
				}
				HdBarChart(
					items = chapterStats.items,
					modifier = Modifier.fillMaxWidth(),
					height = 140.dp,
					tooltipText = { item -> chapterTooltips[item.label.toInt() - 1] },
				)
			}
		}
	}
}

@Composable
private fun InhabitantsSection(
	state: ProjectHome.State,
	isWide: Boolean,
	onShowEntry: (EntryAppearance) -> Unit,
) {
	val typeCounts = state.encyclopediaEntriesByType
	val totalEntries = remember(typeCounts) { typeCounts.values.sum() }
	val hammerColors = LocalHammerColors.current
	val attributions = remember(state.topAppearances, hammerColors) {
		state.topAppearances.map { entry ->
			HdAttributionItem(
				label = entry.name,
				value = entry.sceneCount,
				color = hammerColors.colorForCharacter(entry.entryId),
				onClick = { onShowEntry(entry) },
			)
		}
	}

	HdHairlineSection(
		section = 2,
		title = Res.string.project_home_stat_inhabitants_title.get(),
	) {
		HdResponsiveStrip(isWide = isWide) {
			Column(modifier = Modifier.cell(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				HdMonoLabel(
					text = Res.string.project_home_stat_characters_appearances.get(),
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
				if (attributions.isNotEmpty()) {
					HdMiniBarChart(items = attributions, modifier = Modifier.fillMaxWidth())
				} else {
					HdMetaText(text = Res.string.project_home_stat_characters_appearances_empty.get())
				}
			}
			Column(modifier = Modifier.cell(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				HdMonoLabel(
					text = Res.string.project_home_stat_encyclopedia_entries.get(),
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
				EncyclopediaDonut(
					typeCounts = typeCounts,
					totalEntries = totalEntries,
					modifier = Modifier.fillMaxWidth().height(220.dp),
				)
				EncyclopediaLegend(typeCounts)
				if (state.totalEntryConnections > 0) {
					HdMonoLabel(
						text = Res.string.project_home_stat_connections.get(state.totalEntryConnections),
						color = MaterialTheme.colorScheme.onSurfaceVariant,
					)
				}
			}
			Column(modifier = Modifier.cell(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				HdMonoLabel(
					text = Res.string.project_home_stat_activity.get(DEFAULT_HEATMAP_WEEKS),
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
				if (state.dailyWordTotals.isNotEmpty()) {
					val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
					ActivityHeatmap(
						dailyTotals = state.dailyWordTotals,
						today = today,
					)
					Spacer(Modifier.height(4.dp))
					HdInlineStat(
						label = Res.string.project_home_stat_avg_weekday.get(),
						value = state.writingActivity.avgWeekday.formatDecimalSeparator(),
						valueStyle = MaterialTheme.typography.titleSmall,
					)
					HdInlineStat(
						label = Res.string.project_home_stat_avg_weekend.get(),
						value = state.writingActivity.avgWeekend.formatDecimalSeparator(),
						valueStyle = MaterialTheme.typography.titleSmall,
					)
				} else {
					HdMetaText(text = Res.string.project_home_stat_activity_empty.get())
				}
			}
		}
	}
}

private const val THEMES_TOP_WIDE = 10
private const val THEMES_TOP_NARROW = 7

private val THEMES_SOURCE_ORDER = listOf(
	TaggedEntityType.Scene,
	TaggedEntityType.Note,
	TaggedEntityType.Encyclopedia,
	TaggedEntityType.TimelineEvent,
)

@Composable
private fun colorForTagSource(source: TaggedEntityType): Color {
	val hc = LocalHammerColors.current
	return when (source) {
		TaggedEntityType.Scene -> MaterialTheme.colorScheme.primary
		TaggedEntityType.Note -> hc.thing
		TaggedEntityType.Encyclopedia -> hc.place
		TaggedEntityType.TimelineEvent -> hc.event
	}
}

@Composable
private fun connectiveBreadthCaption(connective: TagBreakdown, short: Boolean): String {
	val isAllFour = connective.breadth >= THEMES_SOURCE_ORDER.size
	return when {
		isAllFour && short -> Res.string.project_home_stat_themes_all_four_short.get()
		isAllFour -> Res.string.project_home_stat_themes_all_four.get(connective.total)
		short -> Res.string.project_home_stat_themes_breadth_of_four_short.get(
			connective.breadth,
		)

		else -> Res.string.project_home_stat_themes_breadth_of_four.get(
			connective.breadth,
			connective.total,
		)
	}
}

@Composable
private fun labelForTagSource(source: TaggedEntityType): String = (when (source) {
		TaggedEntityType.Scene -> Res.string.project_home_stat_themes_source_scenes
		TaggedEntityType.Note -> Res.string.project_home_stat_themes_source_notes
		TaggedEntityType.Encyclopedia -> Res.string.project_home_stat_themes_source_encyclopedia
		TaggedEntityType.TimelineEvent -> Res.string.project_home_stat_themes_source_events
	}).get()

@Composable
private fun ThemesStackedBar(
	tag: TagBreakdown,
	max: Int,
	modifier: Modifier = Modifier,
	height: Dp = 8.dp,
) {
	val safeMax = max.coerceAtLeast(1)
	val fraction = (tag.total.toFloat() / safeMax).coerceIn(0f, 1f)
	Box(
		modifier = modifier
			.height(height)
			.background(MaterialTheme.colorScheme.surfaceVariant),
	) {
		Row(
			modifier = Modifier
				.fillMaxWidth(fraction)
				.fillMaxHeight(),
		) {
			THEMES_SOURCE_ORDER.forEach { source ->
				val count = tag.getCount(source)
				if (count > 0) {
					Box(
						modifier = Modifier
							.weight(count.toFloat())
							.fillMaxHeight()
							.background(colorForTagSource(source)),
					)
				}
			}
		}
	}
}

@Composable
private fun ThemesSection(
	state: ProjectHome.State,
	isWide: Boolean,
	onTagClick: (String) -> Unit,
) {
	val tags = state.tagBreakdowns
	val totalUses = remember(state.tagUsesByType) { state.tagUsesByType.values.sum() }
	val connective = remember(tags) {
		tags.maxWithOrNull(
			compareBy<TagBreakdown> { it.breadth }.thenBy { it.total }
		)
	}

	HdHairlineSection(
		section = 3,
		title = Res.string.project_home_stat_themes_title.get(),
		headerTrailing = {
			HdMonoLabel(
				text = Res.string.project_home_stat_themes_summary.get(
					tags.size,
					totalUses,
				),
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
		},
	) {
		if (isWide) {
			ThemesSectionWide(
				tags = tags,
				connective = connective,
				tagUsesByType = state.tagUsesByType,
				onTagClick = onTagClick,
			)
		} else {
			ThemesSectionNarrow(
				tags = tags,
				connective = connective,
				tagUsesByType = state.tagUsesByType,
				onTagClick = onTagClick,
			)
		}
	}
}

@Composable
private fun ThemesSectionWide(
	tags: List<TagBreakdown>,
	connective: TagBreakdown?,
	tagUsesByType: Map<TaggedEntityType, Int>,
	onTagClick: (String) -> Unit,
) {
	val top = remember(tags) { tags.take(THEMES_TOP_WIDE) }
	val max = top.firstOrNull()?.total ?: 1

	Row(modifier = Modifier.fillMaxWidth()) {
		Column(
			modifier = Modifier.weight(1.55f),
			verticalArrangement = Arrangement.spacedBy(14.dp),
		) {
			top.forEachIndexed { index, tag ->
				ThemesRankedRow(
					rank = index + 1,
					tag = tag,
					max = max,
					onClick = { onTagClick(tag.name) },
				)
			}
			HorizontalDivider(
				thickness = Dp.Hairline,
				color = MaterialTheme.colorScheme.outlineVariant,
			)
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.SpaceBetween,
			) {
				HdMonoLabel(
					text = Res.string.project_home_stat_themes_showing.get(
						top.size,
						tags.size,
					),
				)
				HdMonoLabel(
					text = Res.string.project_home_stat_themes_columns_legend.get(),
				)
			}
		}
		Spacer(Modifier.width(32.dp))
		VerticalDivider(
			thickness = Dp.Hairline,
			color = MaterialTheme.colorScheme.outlineVariant,
		)
		Column(
			modifier = Modifier
				.weight(1f)
				.padding(start = 32.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp),
		) {
			ThemesConnectiveCallout(
				connective = connective,
				onClick = connective?.let { { onTagClick(it.name) } },
			)
			HorizontalDivider(
				thickness = Dp.Hairline,
				color = MaterialTheme.colorScheme.outlineVariant,
				modifier = Modifier.padding(vertical = 8.dp),
			)
			HdMonoLabel(text = Res.string.project_home_stat_themes_distribution.get())
			Column(
				modifier = Modifier.fillMaxWidth(),
				verticalArrangement = Arrangement.spacedBy(10.dp),
			) {
				val distMax = tagUsesByType.values.maxOrNull()?.coerceAtLeast(1) ?: 1
				THEMES_SOURCE_ORDER.forEach { source ->
					val count = tagUsesByType[source] ?: 0
					ThemesDistributionRow(
						source = source,
						count = count,
						fraction = count.toFloat() / distMax,
					)
				}
			}
		}
	}
}

@Composable
private fun ThemesRankedRow(rank: Int, tag: TagBreakdown, max: Int, onClick: () -> Unit) {
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.hdInteractiveRow(onClick = onClick),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(14.dp),
	) {
		HdMonoLabel(
			text = rank.toString().padStart(2, '0'),
			modifier = Modifier.width(24.dp),
		)
		Row(
			modifier = Modifier.weight(1f),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(6.dp),
		) {
			Text(
				text = "#",
				style = MaterialTheme.typography.labelMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
			Text(
				text = tag.name,
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurface,
				maxLines = 1,
			)
		}
		HdMonoLabel(
			text = Res.string.project_home_stat_themes_breadth.get(tag.breadth),
			modifier = Modifier.width(36.dp),
			textAlign = TextAlign.End,
		)
		ThemesStackedBar(
			tag = tag,
			max = max,
			modifier = Modifier.weight(2f),
		)
		Text(
			text = tag.total.formatDecimalSeparator(),
			style = MaterialTheme.typography.titleMedium,
			color = MaterialTheme.colorScheme.onSurface,
			textAlign = TextAlign.End,
			modifier = Modifier.width(40.dp),
		)
	}
}

@Composable
private fun ThemesConnectiveCallout(connective: TagBreakdown?, onClick: (() -> Unit)?) {
	HdMonoLabel(text = Res.string.project_home_stat_themes_most_connective.get())
	if (connective == null) return
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.hdInteractiveRow(onClick = onClick),
		verticalAlignment = Alignment.Bottom,
		horizontalArrangement = Arrangement.spacedBy(6.dp),
	) {
		Text(
			text = "#",
			style = MaterialTheme.typography.headlineSmall,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
		)
		Text(
			text = connective.name,
			style = MaterialTheme.typography.displaySmall,
			color = MaterialTheme.colorScheme.onSurface,
			maxLines = 1,
		)
		if (onClick != null) {
			OpenArrow(style = MaterialTheme.typography.headlineSmall)
		}
	}
	HdMonoLabel(text = connectiveBreadthCaption(connective, short = false))
}

@Composable
private fun ThemesDistributionRow(
	source: TaggedEntityType,
	count: Int,
	fraction: Float,
) {
	Row(
		modifier = Modifier.fillMaxWidth(),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(10.dp),
	) {
		Row(
			modifier = Modifier.width(120.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(8.dp),
		) {
			Box(
				modifier = Modifier
					.size(10.dp)
					.background(colorForTagSource(source)),
			)
			Text(
				text = labelForTagSource(source),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurface,
				maxLines = 1,
			)
		}
		Box(
			modifier = Modifier
				.weight(1f)
				.height(5.dp)
				.background(MaterialTheme.colorScheme.surfaceVariant),
		) {
			Box(
				modifier = Modifier
					.fillMaxWidth(fraction.coerceIn(0f, 1f))
					.fillMaxHeight()
					.background(colorForTagSource(source)),
			)
		}
		HdMonoLabel(
			text = count.formatDecimalSeparator(),
			modifier = Modifier.width(36.dp),
			textAlign = TextAlign.End,
		)
	}
}

@Composable
private fun ThemesSectionNarrow(
	tags: List<TagBreakdown>,
	connective: TagBreakdown?,
	tagUsesByType: Map<TaggedEntityType, Int>,
	onTagClick: (String) -> Unit,
) {
	val top = remember(tags) { tags.take(THEMES_TOP_NARROW) }
	val max = top.firstOrNull()?.total ?: 1
	val rule = MaterialTheme.colorScheme.outlineVariant

	if (connective != null) {
		Column(modifier = Modifier.fillMaxWidth()) {
			HorizontalDivider(thickness = Dp.Hairline, color = rule)
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.hdInteractiveRow(onClick = { onTagClick(connective.name) })
					.padding(vertical = 12.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Column(modifier = Modifier.weight(1f)) {
					HdMonoLabel(text = Res.string.project_home_stat_themes_most_connective.get())
					Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
						Text(
							text = "#",
							style = MaterialTheme.typography.titleMedium,
							color = MaterialTheme.colorScheme.onSurfaceVariant,
						)
						Text(
							text = connective.name,
							style = MaterialTheme.typography.headlineSmall,
							color = MaterialTheme.colorScheme.onSurface,
							maxLines = 1,
						)
						OpenArrow(style = MaterialTheme.typography.titleMedium)
					}
				}
				Column(horizontalAlignment = Alignment.End) {
					Text(
						text = connective.total.formatDecimalSeparator(),
						style = MaterialTheme.typography.headlineSmall,
						color = MaterialTheme.colorScheme.onSurface,
					)
					HdMonoLabel(text = connectiveBreadthCaption(connective, short = true))
				}
			}
			HorizontalDivider(thickness = Dp.Hairline, color = rule)
		}
	}

	Column(
		modifier = Modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(12.dp),
	) {
		top.forEachIndexed { index, tag ->
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.hdInteractiveRow(onClick = { onTagClick(tag.name) }),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(10.dp),
			) {
				HdMonoLabel(
					text = (index + 1).toString().padStart(2, '0'),
					modifier = Modifier.width(18.dp),
				)
				Row(
					modifier = Modifier.width(96.dp),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(4.dp),
				) {
					Text(
						text = "#",
						style = MaterialTheme.typography.labelMedium,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
					)
					Text(
						text = tag.name,
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurface,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
				}
				ThemesStackedBar(
					tag = tag,
					max = max,
					modifier = Modifier.weight(1f),
					height = 6.dp,
				)
				HdMonoLabel(
					text = tag.total.formatDecimalSeparator(),
					modifier = Modifier.width(28.dp),
					textAlign = TextAlign.End,
					color = MaterialTheme.colorScheme.onSurface,
				)
			}
		}
	}

	HorizontalDivider(
		thickness = Dp.Hairline,
		color = rule,
		modifier = Modifier.padding(vertical = 12.dp),
	)
	HdMonoLabel(text = Res.string.project_home_stat_themes_distribution.get())
	val distMax = tagUsesByType.values.maxOrNull()?.coerceAtLeast(1) ?: 1
	val distributionCells: List<@Composable () -> Unit> = THEMES_SOURCE_ORDER.map { source ->
		val count = tagUsesByType[source] ?: 0
		val cell: @Composable () -> Unit = {
			ThemesDistributionCellNarrow(
				source = source,
				count = count,
				fraction = count.toFloat() / distMax,
			)
		}
		cell
	}
	HdHairlineGrid(columns = 2, cells = distributionCells)
}

@Composable
private fun ThemesDistributionCellNarrow(source: TaggedEntityType, count: Int, fraction: Float) {
	Column(
		modifier = Modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(4.dp),
	) {
		Row(
			modifier = Modifier.fillMaxWidth(),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(6.dp),
		) {
			Box(
				modifier = Modifier
					.size(8.dp)
					.background(colorForTagSource(source)),
			)
			Text(
				text = labelForTagSource(source),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurface,
				modifier = Modifier.weight(1f),
				maxLines = 1,
			)
			HdMonoLabel(
				text = count.formatDecimalSeparator(),
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
		}
		Box(
			modifier = Modifier
				.fillMaxWidth()
				.height(3.dp)
				.background(MaterialTheme.colorScheme.surfaceVariant),
		) {
			Box(
				modifier = Modifier
					.fillMaxWidth(fraction.coerceIn(0f, 1f))
					.fillMaxHeight()
					.background(colorForTagSource(source)),
			)
		}
	}
}

@Composable
private fun DevicesSection(state: ProjectHome.State) {
	HdHairlineSection(
		section = 4,
		title = Res.string.project_home_stat_words_per_device.get(),
	) {
		val sorted = remember(state.wordsPerDevice) {
			state.wordsPerDevice.entries.sortedByDescending { it.value }
		}
		val palette = remember(sorted.size) { hdHuePalette(sorted.size) }
		val items = remember(sorted, palette) {
			sorted.mapIndexed { index, (label, words) ->
				HdAttributionItem(label = label, value = words, color = palette[index])
			}
		}
		val maxValue = sorted.firstOrNull()?.value?.coerceAtLeast(1) ?: 1
		HdMiniBarChart(
			items = items,
			modifier = Modifier.fillMaxWidth(),
			maxValue = maxValue,
		)
	}
}

@Composable
private fun AuthorsSection(state: ProjectHome.State) {
	HdHairlineSection(
		section = 4,
		title = Res.string.project_home_stat_words_per_author.get(),
	) {
		val authors = state.wordsPerAuthor
		val palette = remember(authors.size) { hdHuePalette(authors.size) }
		val maxValue = authors.first().words.coerceAtLeast(1)
		val unknownAuthor = Res.string.project_home_stat_unknown_author.get()
		// One width for every author's chart, so their shared maxValue draws bars at the same scale.
		val valueWidth = rememberHdBarValueWidth(
			remember(authors) {
				authors.flatMap { listOf(it.words) + it.devices.values }.map { it.formatDecimalSeparator() }
			}
		)
		Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
			authors.forEachIndexed { index, author ->
				val color = palette[index]
				val items = remember(author, color, unknownAuthor) {
					val devices = author.devices.entries.sortedByDescending { it.value }.map { (label, words) ->
						HdAttributionItem(label, words, color.copy(alpha = 0.55f), labelIndent = 16.dp)
					}
					listOf(HdAttributionItem(author.authorName ?: unknownAuthor, author.words, color)) + devices
				}
				HdMiniBarChart(
					items = items,
					modifier = Modifier.fillMaxWidth(),
					maxValue = maxValue,
					valueWidth = valueWidth,
				)
			}
		}
	}
}

@Composable
private fun EncyclopediaDonut(
	typeCounts: Map<EntryType, Int>,
	totalEntries: Int,
	modifier: Modifier = Modifier,
) {
	val keys = remember(typeCounts) { typeCounts.keys.toList() }
	val counts = remember(typeCounts) { typeCounts.values.toList() }
	if (counts.sum() <= 0) {
		Spacer(modifier = modifier.height(180.dp))
		return
	}

	var hasAnimated by rememberSaveable { mutableStateOf(false) }
	val animationDelay = remember { Random.nextInt(300, 1000) }
	val hammerColors = LocalHammerColors.current
	val slices = remember(keys, counts, hammerColors) {
		keys.mapIndexed { index, type -> HdDonutSlice(counts[index].toFloat(), hammerColors.colorFor(type)) }
	}

	// Touch has no hover, so a tap selects a slice and reveals its count in
	// the donut hole; tapping the slice again or empty space clears it.
	var selectedIndex by remember(keys) { mutableStateOf<Int?>(null) }

	HdDonutChart(
		slices = slices,
		modifier = modifier,
		holeSize = 0.55f,
		animate = !hasAnimated,
		sweepAnimation = tween(
			durationMillis = 800,
			delayMillis = animationDelay,
			easing = LinearOutSlowInEasing,
		),
		onSliceClick = { index -> selectedIndex = if (selectedIndex == index) null else index },
		onBackgroundClick = { selectedIndex = null },
		tooltip = { index ->
			EncyclopediaSliceTooltip(
				type = keys[index],
				count = counts[index],
				color = hammerColors.colorFor(keys[index]),
			)
		},
		label = { index ->
			HdMonoLabel(
				text = keys[index].text,
				color = MaterialTheme.colorScheme.onSurface,
			)
		},
	) {
		val selected = selectedIndex
		Column(
			modifier = Modifier.fillMaxSize(),
			verticalArrangement = Arrangement.Center,
			horizontalAlignment = Alignment.CenterHorizontally,
		) {
			if (selected != null) {
				Text(
					counts[selected].formatDecimalSeparator(),
					style = MaterialTheme.typography.headlineMedium,
					color = hammerColors.colorFor(keys[selected]),
				)
				HdMonoLabel(
					text = (keys[selected].toStringResource()).get(),
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			} else {
				Text(
					totalEntries.formatDecimalSeparator(),
					style = MaterialTheme.typography.headlineMedium,
					color = MaterialTheme.colorScheme.onSurface,
				)
				HdMonoLabel(
					text = Res.string.project_home_stat_donut_entries.get(),
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
		}
	}

	LaunchedEffect(Unit) { hasAnimated = true }
}

/** Each slice's color, type and count, since a donut without hover can't otherwise say. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EncyclopediaLegend(typeCounts: Map<EntryType, Int>) {
	val hammerColors = LocalHammerColors.current
	FlowRow(
		horizontalArrangement = Arrangement.spacedBy(16.dp),
		verticalArrangement = Arrangement.spacedBy(4.dp),
	) {
		typeCounts.filterValues { it > 0 }.forEach { (type, count) ->
			Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
				Box(Modifier.size(8.dp).background(hammerColors.colorFor(type)))
				HdMetaText(
					text = Res.string.project_home_stat_donut_tooltip.get(
						type.toStringResource().get(),
						count.formatDecimalSeparator(),
					),
				)
			}
		}
	}
}

@Composable
private fun EncyclopediaSliceTooltip(
	type: EntryType,
	count: Int,
	color: Color,
) {
	Surface(
		color = MaterialTheme.colorScheme.inverseSurface,
		contentColor = MaterialTheme.colorScheme.inverseOnSurface,
		shape = RoundedCornerShape(4.dp),
		shadowElevation = 4.dp,
	) {
		Row(
			modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(8.dp),
		) {
			Box(modifier = Modifier.size(8.dp).background(color))
			HdMonoLabel(
				text = Res.string.project_home_stat_donut_tooltip.get(
					(type.toStringResource()).get(),
					count.formatDecimalSeparator(),
				),
				color = MaterialTheme.colorScheme.inverseOnSurface,
			)
		}
	}
}

@Composable
private fun ProjectHomeMenu(
	component: ProjectHome,
	canSync: Boolean,
	isLoadingStats: Boolean,
	tipAnchors: HdCoachMarkAnchors,
) {
	var expanded by remember { mutableStateOf(false) }
	var helpOpen by rememberSaveable { mutableStateOf(false) }

	Box {
		IconButton(
			onClick = { expanded = true },
			modifier = Modifier.testTag(PROJECT_HOME_MENU_TAG)
				.hdCoachMarkAnchor(tipAnchors, NuxHint.ProjectHomeHelp)
				.hdCoachMarkAnchor(tipAnchors, NuxHint.ProjectHomeExport),
		) {
			Icon(
				Icons.Default.MoreVert,
				tint = MaterialTheme.colorScheme.onBackground,
				contentDescription = Res.string.project_home_menu_button.get(),
			)
		}

		HdDropdownMenu(
			expanded = expanded,
			onDismissRequest = { expanded = false },
		) {
			DropdownMenuItem(
				text = { Text(Res.string.global_search_button.get()) },
				onClick = {
					component.showGlobalSearch()
					expanded = false
				},
			)

			DropdownMenuItem(
				text = { Text(Res.string.project_home_menu_images.get()) },
				onClick = {
					component.showImageGallery()
					expanded = false
				},
			)

			DropdownMenuItem(
				text = { Text(Res.string.project_home_action_export.get()) },
				onClick = {
					component.beginProjectExport()
					expanded = false
				},
			)

			if (canSync) {
				DropdownMenuItem(
					text = { Text(Res.string.project_home_action_sync.get()) },
					onClick = {
						component.startProjectSync()
						expanded = false
					},
				)
			}

			DropdownMenuItem(
				text = { Text(Res.string.project_home_refresh_stats_button.get()) },
				enabled = !isLoadingStats,
				onClick = {
					component.refreshStatistics()
					expanded = false
				},
			)

			if (component.supportsBackup()) {
				DropdownMenuItem(
					text = { Text(Res.string.project_home_action_backup.get()) },
					onClick = {
						component.createBackup { _ ->
							expanded = false
						}
					},
				)
			}

			PluginActionMenuItems(ActionPlace.Project, itemId = null, onChosen = { expanded = false })

			DropdownMenuItem(
				text = { Text(Res.string.help_button.get()) },
				modifier = Modifier.testTag(HELP_BUTTON_TAG),
				onClick = {
					expanded = false
					helpOpen = true
				},
			)

			HorizontalDivider()
			DropdownMenuItem(
				text = { Text(Res.string.project_window_menu_item_close.get()) },
				onClick = {
					component.closeProject()
					expanded = false
				},
			)
		}
	}
	if (helpOpen) HelpDialog(screen = HelpScreen.ProjectHome, onDismiss = { helpOpen = false })
}
