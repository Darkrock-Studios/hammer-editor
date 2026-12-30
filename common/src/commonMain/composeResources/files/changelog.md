## [4.1.0] - 2026-12-30

New features
- iOS: plugins are here. Install grammar checkers, name generators, exporters and more, as on desktop and Android
- Plugins can ask for a file, show formatted text on their pages, and update a page as you make choices (plugin SDK 1.1)

Improvements
- Adding references to a scene works like the timeline picker: every entry is listed right away, and you can tick several at once
- Scene references also match plurals of an entry's name, so "Astras" finds Astra. Plurals follow the project's language
- Page Up, Page Down and the arrow keys scroll the reader
- The add tag and add alias dialogs are ready to type in when they open, and Enter adds what you typed
- Long encyclopedia entries no longer make very tall cards
- A plugin that needs more memory than your device can give it is refused with the reason, instead of failing when it runs
- Translations and dependencies updated

Fixes
- Sync: work done while signed out is no longer lost when you sign back in. Work that earlier versions had stopped syncing is repaired the first time you open or sync the project
- Sync: after a sync fails partway, another device can no longer overwrite the items that did upload
- Sync: restoring a backup keeps items that were deleted on another device after the backup was made
- Sync: one item that can't be saved no longer stops the rest of the project from downloading
- Sync: a new project with the same name as one renamed on another device is now synced as "Name (2)" instead of getting stuck
- Sync: an interrupted sync no longer leaves drafts, scene details or timeline placements behind
- A failed or cancelled login no longer signs you out of the account you were using
- Closing a project no longer crashes if the timeline can't be saved, or replaces a damaged timeline with an empty one
- Export: bold and italic tags no longer show up as text in PDF, Word and RTF files, and text in [brackets] is no longer dropped
- Android: double-tapping Shift turns on Caps Lock again instead of opening the command palette
- Linux: fix the app sometimes crashing at launch
- macOS: fix a crash when opening the library list in About
- Desktop: hovering over navigation and icon buttons shows again in the dark theme
