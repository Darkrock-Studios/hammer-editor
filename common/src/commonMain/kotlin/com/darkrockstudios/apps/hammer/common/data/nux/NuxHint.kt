package com.darkrockstudios.apps.hammer.common.data.nux

/** A one-time coach mark. [id] is persisted, so never change one once shipped. It only shows on [platforms]. */
enum class NuxHint(val id: String, val platforms: Set<NuxPlatform> = NuxPlatform.entries.toSet()) {
	/** Describes the swipe in the Android `SceneItemActionContainer` actual. */
	SceneListSwipeMenu("scene_list.swipe_menu", setOf(NuxPlatform.Android)),

	/** Describes the context menu in the desktop `SceneItemActionContainer` actual. */
	SceneListContextMenu("scene_list.context_menu", setOf(NuxPlatform.Desktop)),
	SceneListReorder("scene_list.reorder"),

	/** Points at the split button's arrow, the only way to create a group. */
	ProjectListNewGroup("project_list.new_group"),

	/** Points at the editor's overflow menu, the only way to save or view drafts with a mouse or finger. */
	SceneEditorDrafts("scene_editor.drafts"),

	/** Points at the editor's full-screen button, which enters focus mode. */
	SceneEditorFocusMode("scene_editor.focus_mode"),

	/** Points at the format bar's overflow menu, which holds find and replace and the text size. */
	SceneEditorFormatMenu("scene_editor.format_menu"),

	/** Points at the entry's overflow menu, the only way to reach Rename Everywhere. */
	EncyclopediaRenameEverywhere("encyclopedia.rename_everywhere"),

	/** Points at the timeline title, which opens the switcher. */
	TimelineSwitcher("timeline.switcher"),

	/** Describes the long-press peek on an event in the dated drawing. */
	TimelineEventPeek("timeline.event_peek", setOf(NuxPlatform.Android, NuxPlatform.Ios)),

	/** Describes the hover peek on an event in the dated drawing. */
	TimelineEventHover("timeline.event_hover", setOf(NuxPlatform.Desktop)),

	/** Points at the project home's overflow menu, the only way to export. */
	ProjectHomeExport("project_home.export"),

	/** Points at the header's overflow menu, which holds Help. */
	ProjectHomeHelp("project_home.help"),

	/** Points at the header's settings button, which opens the project's own settings. */
	ProjectHomeSettings("project_home.settings"),

	/** Points at the header's images button, which opens the project's image gallery. */
	ProjectHomeImages("project_home.images"),
}
