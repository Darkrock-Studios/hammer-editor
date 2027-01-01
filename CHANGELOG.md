# Changelog

## [4.1.1] - 2026-12-31

- Fix: Windows MSI installs crashing on launch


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


## [4.0.4] - 2026-12-12

- Remove unused Android permissions


## [4.0.3] - 2026-12-8

- Fix scenes being re-synced (and re-backed up) on the next launch after closing a project they weren't edited in
- Fix the Linux snap hanging at startup or exit when it can't write Java preferences
- Fix the `hammer` command line tool and MCP server failing to read a scene when the default draft name couldn't be loaded
- Fix the press ripple not drawing on buttons and list items that use Hammer's focus frame
- First-visit tips on the project list, scene editor, encyclopedia, timeline and project home, pointing out New group, scene drafts, find and text size, Rename Everywhere, the timeline switcher, the event peek, export, focus mode, Help, Settings and Images
- Manage plugins links to the plugin site
- Command line help now points at the command list, and a group's commands are listed under it
	


## [4.0.2] - 2026-12-7

- Fix Microsoft store
- Fix Apple stores
- Fix DEB and RPM app icons


## [4.0.1] - 2026-12-6

- Fix Microsoft and Google store publishing


## [4.0.0] - 2026-12-6

New features
- Client plugins: sandboxed WebAssembly plugins add things like grammar checking, name generators and exporters. Install a plugin from a package, give it only the permissions it asks for, and turn it on or off per project from Project Settings. Plugins can check text, add settings, reach hosts they declare, and open their own pages
- Grammar checking: the LanguageTool plugin can use your Hammer server, with no key or address to enter, where the server offers it. Text you check is sent to that server, including text in projects you don't sync
- Images: pictures are now part of your project and sync with it. Encyclopedia entries hold several images, scenes, notes and timeline events can embed them, and a project can have a cover. Set a picture's size and alignment in a scene. Markdown export produces a zip with the images, and export plugins can embed them
- Timeline 2.0: place scenes and encyclopedia events on a story-time timeline, with lanes, milestones and references. Choose a manual order, or dated on a Story or Gregorian calendar and the timeline draws to scale. A project can hold several timelines
- Co-authoring: invite another Hammer account by email from the website and they can write in your project, syncing it like another of your devices. Up to five co-authors per project; only the owner can rename, move, delete or share it. Writing statistics show words by author
- Project groups: nest projects in groups on the project list, and the groups sync
- Sync: a project can be kept on this device only, from its menu on the project list, while the rest of your projects go on syncing
- Export: Word export produces Standard Manuscript Format for submitting to editors, agents and publishers. A title page (or a short story first page) with your contact details and word count, double spacing, a running header, and `#` between scenes. Options for the short story layout and Classic (Courier)
- Keyboard: drive a project without the mouse. Ctrl/Cmd+1 to 5 jump between Home, Story, Notes, Encyclopedia and Timeline, F6 moves between panes, the arrow keys and Enter work in the scene tree and lists, Esc steps out one level at a time, Ctrl/Cmd+K opens a command palette and F1 lists every shortcut. Menus and tooltips show their shortcuts
- Text editor: align paragraphs left, center, right or justified; an extended format bar with highlight, task lists and tables; and an optional smart punctuation setting for curly quotes, dashes and ellipses
- Rename an encyclopedia entry and every mention of it follows
- A first-run slideshow, in-app help and first-visit tips for new writers. The example project is updated and re-cut into 44 scenes
- Desktop: a `hammer` command line tool and MCP server run the same operations plugins use, so you can script your projects
- Desktop: Linux builds for arm64, including Raspberry Pi (Zero 2 W and up), as the full app or headless
- Android: nightly auto-sync, on by default once a server is connected, runs while the device is charging
- Two-factor sign-in: add an authenticator app to your account from the website, and the apps ask for the code at login. Recovery codes are issued when you enroll
- Web: a story can carry a mature content warning that readers confirm before reading
- Web: authors can add a portrait to their author page
- Web: a story dashboard and chapter reader for authors, and a cover page and text size for published stories

Improvements
- UI 2.1: every screen and dialog reworked to cut duplicated information, with consistent dialogs, buttons and empty states
- Words are split by the Unicode default word boundaries, which changes how some languages are counted
- Shortcuts: Ctrl/Cmd+W now closes the open scene, note, entry or event; Ctrl/Cmd+Shift+W closes the project. On macOS, project shortcuts use Cmd only, leaving Control for text editing
- Export: Word files open more reliably in other word processors
- Top-level items in the scene list are marked as chapters
- Long dropdowns can be searched by typing. Name filters ignore accents as well as case
- Esc closes the editor's spell check menu
- Notes can grow to the height of the window and show their images on cards. Creating a note or timeline event offers to insert an image
- Drawn timeline events open full screen on phones
- Writing statistics count each word you type once. Autosaves landing mid-word, fixed typos, undone deletions, moved or pasted-back text and text arriving by sync or a draft restore no longer add words. On a co-authored project, Today, Last 7 days, the streak, the heatmap, goals and words by device show your own words
- Sync: conflict screens highlight what differs, two devices can sync one project at the same time, and an account sync no longer waits on a project that is already syncing
- Names are limited by what their file name can hold
- Desktop: the app bundles a JDK 25 runtime and smaller, optimized jars
- Desktop: macOS DMG and pkg installers are signed and notarized, so Gatekeeper opens them
- Wear OS: the watch syncs only while charging
- Translations and dependencies updated

Fixes
- A failed scene save now tells you, and a scene's recovery file no longer restores stale text after a failed delete
- Scenes, drafts, notes, encyclopedia entries and the timeline are written so a crash or full disk can't leave one half saved
- The app keeps running when a project's files can't be read, instead of failing to start
- Sync: fixed edits being lost or files torn when a sync ran while you were typing, duplicated uploads after a failed sync, stale statistics and entry lists after a sync renumbers items, and a second device failing when two synced at once
- A fresh install no longer deletes an existing "Alice In Wonderland" project when it installs the example; the project is backed up first
- Linux: the app starts when launched without a UTF-8 locale
- Windows: foreign ANGLE DLLs no longer break the desktop app
- Whole-word search and counts work for text beyond the basic Unicode range
- Web: private share passwords are no longer carried in every link, and pin names with non-Latin letters work
- Web: a signed-in reader counts once per story

Server operators
- 4.0 upgrades from 3.12.0 or later only. The SQLite storage of releases before 3.1.0 and its automatic migration are gone, so run 3.12.0 once first. A server whose encryption still depends on a bare `server.secret` refuses to start and points you at `migrate-secret`
- Two-factor sign-in with an authenticator app, and a `reset-admin-password` command
- Co-authoring tables and invitations; accounts need a pen name to take part
- Grammar checking through your server: turn it on with `languageToolEnabled` or `HAMMER_LANGUAGETOOL_URL`, then watch usage on the monitoring overview
- A redesigned home page with promo, community and minimal modes, and a dashboard split into Stories, Account and Security tabs
- Back up your database before upgrading


## [3.12.3] - 2026-11-27

- Fix WearOS GooglePlay release

## [3.12.2] - 2026-11-21

- Projects with several files claiming the same id now open. Identical copies are merged automatically, and a new dialog lets you choose which of the rest to keep. Sync waits until they are resolved
- Items of different types that share an id are renumbered, so sync uploads all of them instead of only one
- Writing statistics: autosaves landing mid-word, fixed typos, undone deletions, moved or pasted-back text and text arriving by sync or a draft restore no longer add words, and punctuation or formatting changes are not new words. "This week" is now "Last 7 days", which is what it always measured
- Sync no longer leaves synced scenes behind as unsaved edits, and skips downloading a scene that has unsaved edits
- Sync keeps a scene's missing created and edited dates missing instead of filling them per device, which made other devices conflict on scenes they had only opened
- Settings shows a sync server whose login has lapsed, with Log In Again and Remove Server
- Projects open even when a file sync tool such as Syncthing leaves its own files in the scene buffers folder
- Fix a crash when renaming the same scene twice
- Fix a crash when an encyclopedia entry can't be read
- Story ideas show a warning when the ideas folder can't be read
- Show an error when deleting a project fails
- Updated translations
- Server: author avatars show the pen name's initial
- Server: health check endpoints for uptime monitors
- Web: a new home page masthead

## [3.12.1] - 2026-10-24

- Fix crash with syncthing conflict files
- Fixed several crashes in text editor
- Improved text editor format buttons
- Server: Fixed Next/Back author page buttons
- Fix snap package spell checking


## [3.12.0] - 2026-10-5

New features
- Reader Mode: read your story as prose, one chapter at a time, instead of through the scene editor. Open it from the Read button under the scene list, the book icon in the scene editor, or the editor menu. The scene list becomes a table of contents, and the reader has its own font size
- Export: three new options in the Export Story dialog. Number chapter titles, pick a font (Word, RTF and EPUB), and choose whether to keep blank lines between paragraphs
- Android and iOS: an OLED theme, the dark theme on a pure black background
- Desktop (Windows and Linux installs from GitHub): Hammer tells you when a newer release is out and can update itself from the project list or the About screen. macOS DMG installs are told and sent to the release page. Automatic checks can be turned off in Settings
- Text editor 3.0: Huge improvements in input and performance
- Text editor: change the text size with Ctrl/Cmd and Plus, Minus or 0, or from the format bar's overflow menu
- Text editor: Delete in the right-click menu
- Turkish translation
- Web: a fifth reader reaction on public stories, "Surprised me"

Improvements
- Syncing with unsaved work now asks Save, Discard or Cancel first, where before it silently saved every unsaved scene
- Open notes, timeline events, encyclopedia entries and the scene title, outline and notes refresh when a sync or conflict resolution changes them. An edit in progress keeps its draft
- The Backup Manager lists backups of projects that are no longer on disk, so a deleted project can be restored
- Exports no longer number chapter titles unless you turn the new option on. Word, RTF, PDF and Markdown used to number them always
- Text editor: the heading button writes real Markdown headings, and Hammer's shortcuts land on the same keys on non-QWERTY layouts
- Android: a launch splash screen on every supported version
- Translations and dependencies updated

Fixes
- Android: unsaved scene edits could be lost when the app was closed in the background. They now come back as unsaved scenes the next time the project opens   [#983]
- Export: unsaved scene edits were left out of the exported file   [#983]
- Restoring a backup from the Backup Manager made the project disappear from the project list
- Choosing Discard on close with automatic sync on still saved and uploaded the discarded scenes
- PDF export: long paragraphs ran off the bottom of the page or left large blank gaps
- Android: a crash on launch when the saved login could not be decrypted, for example after restoring the device from a backup. You are asked to sign in again
- iOS: a crash when tapping into a text editor
- Server URL, number, tag and word-list fields no longer autocorrect or capitalize, which put a space after each "." in a server URL
- Encyclopedia references no longer match a name inside a longer word with accented or non-Latin letters ("Ana" in "Anaïs")


## [3.11.0] - 2026-9-24

New features
- Web: signed-in readers can leave kudos at the end of a publicly published story, picking up to four craft chips and one reaction. Kudos are anonymous: authors see per-chip totals on their story page, and a chip appears on the public page once three readers have picked it. Authors can turn kudos off for any story

Improvements
- Word counts no longer count standalone Markdown markers such as horizontal rules, heading marks, bullets and blockquote markers as words. The server now counts the same way, so both give the same number
- Android and Wear OS builds are now shrunk and obfuscated with R8
- Translations and dependencies updated

Fixes
- Text editor: numpad navigation keys and numpad Enter now work
- Text editor: keyboard (IME) edits are applied right away, and the keyboard is told about each one only once
- Text editor: spelling underlines stay on the right words while you keep typing
- Text editor: the formatting you picked for new text is kept after unrelated updates
- Text editor: fixed crashes and misplaced carets when drawing the cursor or moving it during a layout change
- Wear OS: pairing with the phone app works in release builds


## [3.10.1] - 2026-9-23

- Fix Android Wear release


## [3.10.0] - 2026-9-20

New features
- A Wear OS watch app: dictate notes into your projects and capture story ideas from your wrist, then sync them on their own. Pair it from your phone, or sign in on the watch directly
- Add words to a project's own spelling dictionary, either from "Add to dictionary" on a flagged word in the editor or from the word list in Project Settings under Spell checking. The list syncs with the project
- Encyclopedia entry names and draft names accept the same characters project and scene names already did: punctuation like . , ! ? : ( ) & - " and non-Latin letters
- Copy Diagnostics on the About screen puts your version, system details, recent log, and newest crash report on the clipboard, so a bug report can carry its own diagnostics
- Desktop: Export Logs saves a zip wherever you choose, which works even where opening the log folder does not

Improvements
- A failed login says what actually went wrong instead of answering with a bare 401, and a self-hosted server logs which failure occurred
- Account creation reports policy problems, real conflicts, and Allowed Users rejections distinctly
- Builds record which store or channel they came from, which shows up in diagnostics
- Translations updated for German, Spanish, French, Italian, Portuguese (Brazil), and Ukrainian
- Web: the home page offers the iOS app, which now shares one App Store listing with macOS

Fixes
- Desktop (Microsoft Store): the app crashed on its first network call and could not sync at all
- Client: email and password fields no longer capitalize the first character as you type, which could create an account with a password you could not reproduce elsewhere
- Client: a network failure occurring before any request was sent showed a raw Java error instead of a real message
- Text editor: the spelling suggestions menu could stick on "Loading" when the editor re-anchored it
- Sync: clients on different versions no longer fail an entire sync over a field one side does not recognize
- Sync: a failed sync no longer ends by logging "Sync complete!"
- Web: previous and next page links on the community feed and authors pages


## [3.9.8] - 2026-9-12

iOS Release fix


## [3.9.7] - 2026-9-4

iOS Release fix


## [3.9.6] - 2026-9-3

Release fix


## [3.9.5] - 2026-9-1

Release fix


## [3.9.4] - 2026-8-22

Fix widgets not doing anything


## [3.9.3] - 2026-8-22

Bug fixes


## [3.9.2] - 2026-8-21

- Fix MacOS Crash
- Fix Android widgets not working


## [3.9.1] - 2026-8-18

- Fix sharing scene order
- Fix PDF export crash
- Fix MacOS crash on start
- Added configurable timezone for server admins


## [3.9.0] - 2026-8-16

New features
- Export only the scenes you choose, in every export format
- Private web shares can be limited to a selection of scenes
- Encyclopedia entry names and aliases feed the spell check dictionary, so your invented names stop being flagged as misspelled. Controllable globally, per project, and per entry
- Scenes now connect to every kind of Encyclopedia entry, not just People and Places
- Drag the editor's edge to set how wide it gets on large screens
- Server: search the Allowed Users list by email

Improvements
- Logging in to a new server asks whether to merge or replace, and only asks when local work is actually at stake
- Published stories and every export now lay prose out the way the editor shows it, line for line
- A scene opens for typing immediately instead of waiting for spell check to finish
- Scene tree nesting is easier to read
- Save all moved from Ctrl+Alt+S to Ctrl+Shift+S, so AltGr layouts keep their characters
- Desktop (Linux): runs natively on Wayland instead of being forced through XWayland
- Web: the editorial review dialog's scene list uses the full height of the window
- Italian translation added, and translations updated for German, Spanish, French, Italian, Portuguese (Brazil), and Ukrainian
- Server: Argon2 password hashing no longer loads a native library, which fixes signup and login on hosts that mount the data volume noexec

Fixes
- Client: scenes in a folder holding exactly ten items could go blank and export empty
- Client: sync could fail when a folder crossed a ten-item boundary
- Client: unsaved edits survive a device rotation on Android
- Client: AltGr chords no longer close the app on Turkish, German, and Polish layouts
- Client: crash when closing a project with the scene metadata panel open
- Sync: renaming a project onto the name of one you had deleted
- Sync: project settings could be wiped when a project moved to a different server
- Sync: a local project sharing a name with a server project could leave a duplicate behind
- Server: sync could hang indefinitely on hosts with a shallow entropy pool
- Server: concurrent sync sessions could be handed colliding sync ids
- Server: API errors returned a 500 instead of falling back to English when a translation was missing
- Web: Allowed Users paging could repeat and skip entries


## [3.8.2] - 2026-8-11

New features
- Web: public sign-up page, so an allowed user can create an account without installing the app
- Server: the Allowed Users list is now always enforced; the old whitelist toggle is gone

Improvements
- Server: web sign-ins are now recorded in the security audit trail, alongside app sign-ins
- Server: admin instance messages render as Markdown, so links, emphasis, and lists work in them
- About: Dark Rock Studios attribution moved into its own "Studio" section with a full-screen Cairn overlay
- Desktop: dropped the JetBrains Runtime requirement; builds run on stock Temurin OpenJDK now
- Translations updated for German, Spanish, French, Italian, Portuguese (Brazil), and Ukrainian

Fixes
- Desktop (macOS): fixed a crash on launch
- Desktop (Linux/Snap): fixed a crash on launch


## [3.8.1] - 2026-8-8

Improvements
- Desktop window decoration migrated to the Nucleus TAO backend
- Server: trustProxyForwarding option reads real client IPs from X-Forwarded-* headers when running behind a reverse proxy, so the login rate limiter, login audit trail, and story reader counts reflect actual clients instead of the proxy
- Translations updated for German, Spanish, French, Italian, Portuguese (Brazil), and Ukrainian
- Rendered stories now use real book typography: indented lists, a centered scene-break ornament, tinted blockquotes, and deliberate blank-line spacing between paragraphs

Fixes
- Client: text editor no longer drops block structure (horizontal rules, images, code fences) when a scene loads
- Client: font size changes no longer flatten list and blockquote indents
- Client: typed text after a size change could lose the paragraph's body style
- Client: F3 and Ctrl+Alt+S sync shortcuts work from anywhere in the project window
- Client: tag suggestion chips could add the typed prefix instead of the selected tag
- Sync: projects with a stale cached server id could get stuck failing "410 Gone" instead of recreating
- Web: ~~strikethrough~~ rendered as literal tildes instead of struck-through text


## [3.8.0] - 2026-8-4

https://hammer.ink/blog/news/hammer-3-8-0

### New features

- Set the language a project is written in, and have spell check follow it
- Self-service account deletion from the web dashboard, with an admin restore window
- Import and export documents as HTML, alongside Markdown
- "What's New" release notes shown in-app with no network request, and reopenable from About
- Import preview warns when a scene comes in unusually large, so a failed chapter split doesn't quietly collapse a manuscript into one scene

### Improvements

- Text editor: faster typing and relayout, word-wise undo with a much deeper history, and rich copy and paste that preserves formatting between apps
- Text editor: platform-correct key bindings on macOS, and AltGr chords type their character instead of firing shortcuts
- Large Markdown imports are dramatically faster: 1600 scenes went from 37 seconds to about 3
- Search matches the rendered prose, resolving Markdown escapes and formatting
- Tag search matches accented and non-latin characters, and searches entry names as well as bodies
- Scene drag and drop stays accurate while the list autoscrolls
- Chapter detection on Markdown import understands Setext-style and bold titles
- Visible scrollbars on scrolling screens, and scroll-away footers float over their lists
- Translations updated for German, Spanish, French, Italian, Portuguese (Brazil), and Ukrainian
- Server: the setup page can create the initial admin account
- Server: a self-hosted server not serving HTTPS now reports a clear error instead of "Network error"
- Server: smaller Docker image
- Web: error responses show a toast instead of failing silently

### Fixes

- Client: importing a very large story no longer freezes the app
- Client: scene drag could grab the wrong row
- Client: literal `**` and `_` left around emphasis imported from RTF
- Client: sync server URLs are normalized consistently when saved
- Client: a number of text editor crashes around undo, paste, and joined paragraphs
- Web: htmx requests denied access landed on a blank page instead of being redirected
- Web: broken download link on the home page


## [3.7.2] - 2026-7-27

[Improve]
- Translations updated for German, Spanish, French, Italian,
Portuguese (Brazil), and Ukrainian
- Web: faster page loads and accessibility fixes across hammer.ink
- Web: Redesign home page

[Server operators]
- Official Docker image for self-hosting the sync server


## [3.7.1] - 2026-7-23

- Fix Mac app store metadata


## [3.7.0] - 2026-7-21

[New]
- Encyclopedia: search by #tag, combined with name search
- Desktop: Ctrl+Q closes the app from the project selection window
- Crash reports now include the full stack trace in the exported logs
(Android, Desktop, and iOS)

[Improve]
- Server connections are now HTTPS-only. If you sync with a self-hosted
server over plain HTTP, it must be put behind HTTPS before upgrading.
- Web: story reader pages load faster and link previews now show a proper
title, description, and image when shared
- Web: sitemap and search engine discovery for public stories
- Web: reader stats no longer count bounces as reads
- Web: optional Terms of Service and Privacy Policy pages, with a
two-tier footer

[Fix]
- Web: error when saving your bio
- Client: Text editor crash

[Server operators]
- Optional Terms of Service acceptance gate on account creation
- Whitelist invites can be given an expiry date
- Configurable disk cache directory
- Configurable extra navigation links


## [3.6.1] - 2026-7-12

- [New] Re-added translations
- [New] iOS can now export logs
- [Fix] Encyclopedia image selection
- [Fix] Focus mode UI padding on Desktop


## [3.6.0] - 2026-7-7

[New]
- Ideas: capture ideas for new stories
- Project Tags: tag your projects and filter the project list by tag
- "Move To" dialog for moving a scene to an exact spot
[Improve]
- Writing activity reliability improvements
- More reliable sync with automatic self-healing when data gets out of step
[Fix]
- Crash when importing an image on iOS
- Crash on some Linux systems
- Notes could revert to an older version during sync


## [3.5.3] - 2026-6-30

- [Fix] Several sync protocol bugs
- [Fix] Spellcheck not respecting disable setting


## [3.5.2] - 2026-6-29

- [Fix] More hang on start when upgrading older clients
- [Fix] iOS crash on start
- [Fix] Restore hover values in Project home dashboard


## [3.5.1] - 2026-6-27

- [Fix] Hang on start when upgrading older clients
- [Fix] Crash when deleting a scene


## [3.5.0] - 2026-6-27

- [New] Import existing stories (from Markdown or RTF) from the new-project flow
- [New] New export format: RTF
- [New] Draft compare: Paragraph move highlighting
- [Fix] Editor undo/redo getting broken by formatting
- [Fix] Timeline reordering events snapping back into place
- [Fix] Breaking change: Sync API URLs now only use project IDs
- Security hardening: sync auth tokens encrypted at rest, file write sandboxing, max image size enforced


## [3.4.2] - 2026-6-23

- [Fix] Server security hardening


## [3.4.1] - 2026-6-23

- [Fix] Server session token hmac fix


## [3.4.0] - 2026-6-22

- [New] Shortcuts: Ctrl+W (close project), Ctrl+Q (quit), Ctrl+Alt+S (save all)
- [Fix] Markdown import maps heading levels to scene/group hierarchy
- [Fix] Warn before discarding unsaved timeline edits on close
- [Fix] Backups missing from Manage Backups
- [Fix] Spell-check crash
- [Fix] scene-tree flicker and performance
- [Fix] Allow Windows reserved names in scene/group titles
- [New] Server: Improved cryptography key management
- [Fix] Server: Reworked project URLs to fix 404s


## [3.3.1] - 2026-6-16

[New/Client] Added more text editor keyboard shortcuts (bold, italic and strikethrough, and more)
[New/Server] Active Users metric on the monitoring dashboard
[New/Server] Per-story reader counter and unique active-users metrics
[Improve/Server] Monitoring dashboard distinguishes client-fault from server-fault errors
[Fix/Server] Error-rate metric now includes exception-driven errors
[Fix/Server] Dashboard time buckets now roll over correctly
[Fix/Web] Editorial review character escaping
[Fix/Web] Mobile nav drawer rendering beneath page content


## [3.3.0] - 2026-6-13

- [New/Web] New Feature: Request editor review
- [New/Client] Added .docx export format
- [New/Sync] Faster syncing with many projects
- [Fix] Improved PDF export
- [Fix] Many many iOS bugs
- [Fix] Timeline drag-to-reorder
- [New/Client] Removed Timeline sorting
- [Fix] Rich text editor bugs


## [3.2.1] - 2026-6-10

- [Fix] several iOS crashes
- [Fix] Sync error where scenes always conflicted with them selves
- [Fix] Sync server now allows a client to reclaim it's token
- [Improve] Desktop/iOS can now select their spell check language


## [3.2.0] - 2026-6-8

- Added PDF export option
- Re-enabled public-storage of projects on F-Droid builds
- Improved text input: Dead Key keyboards now supported on desktop
- Server admin panel now includes a monitoring dashboard
- Fixed notifications/toasts not appearing on Android
- Fixed a crash when opening projects with older saved data
- Refactored Domain layer to improve testability
- Performance improvements for the Scene Tree


## [3.1.3] - 2026-6-4

- EPUB export! Now with a Table of Contents and custom file naming
- Visualdiffs when comparing drafts and merging sync conflicts
- Distraction-free editing: phones hide everything but the editor while typing
- New desktop splash screen
- Timeline Z-A sort option
- More reliable sync error handling
- Faster Linux AppImage delta updates
- Fix: Spellcheck disabling
- Fix: Sync re-ID error
- Updated translations
- Server: Migrate DB to Postgres
- Server: Optional analytics


## [3.1.2] - 2026-6-3

- EPUB export! Now with a Table of Contents and custom file naming
- Visualdiffs when comparing drafts and merging sync conflicts
- Distraction-free editing: phones hide everything but the editor while typing
- New desktop splash screen
- Timeline Z-A sort option
- More reliable sync error handling
- Faster Linux AppImage delta updates
- Fix: Spellcheck disabling
- Fix: Sync re-ID error
- Updated translations
- Server: Migrate DB to Postgres
- Server: Optional analytics


## [3.1.1] - 2026-6-2

- EPUB export! Now with a Table of Contents and custom file naming
- Visualdiffs when comparing drafts and merging sync conflicts
- Distraction-free editing: phones hide everything but the editor while typing
- New desktop splash screen
- Timeline Z-A sort option
- More reliable sync error handling
- Faster Linux AppImage delta updates
- Fix: Spellcheck disabling
- Crash fixes
- Updated translations
- Server: Migrate DB to Postgres
- Server: Optional analytics


## [3.1.0] - 2026-6-1

- EPUB export! Now with a Table of Contents and custom file naming
- Visualdiffs when comparing drafts and merging sync conflicts
- Distraction-free editing: phones hide everything but the editor while typing
- New desktop splash screen
- Timeline Z-A sort option
- More reliable sync error handling
- Faster Linux AppImage delta updates
- Fix: Spellcheck disabling
- Crash fixes
- Updated translations
- Server: Migrate DB to Postgres
- Server: Optional analytics


## [3.0.3] - 2026-5-17

- Complete UI redesign!
- Global Search: Ctrl + Shift + F
- Tags on everything! Help organize your notes, scenes, and more
- Connections: Scenes now understand what Encylopedia entries are related to them
- Writing Activity Tracker: Keep motivate to keep writing!
- New Android widgets
- Rich Text support in Notes, Encylopedia, and Timeline
- Rewritten android text input
- Made stats interactive
- Fixed short cuts
- Microsoft store fixes
- Crash fixes


## [3.0.2] - 2026-5-15

- Complete UI redesign!
- Global Search: Ctrl + Shift + F
- Tags on everything! Help organize your notes, scenes, and more
- Connections: Scenes now understand what Encylopedia entries are related to them
- Writing Activity Tracker: Keep motivate to keep writing!
- New Android widgets
- Rich Text support in Notes, Encylopedia, and Timeline
- Rewritten android text input
- Made stats interactive
- Fixed short cuts
- Microsoft store fixes


## [3.0.1] - 2026-5-14

- Complete UI redesign!
- Global Search: Ctrl + Shift + F
- Tags on everything! Help organize your notes, scenes, and more
- Connections: Scenes now understand what Encylopedia entries are related to them
- Writing Activity Tracker: Keep motivate to keep writing!
- New Android widgets
- Rich Text support in Notes, Encylopedia, and Timeline
- Rewritten android text input
- Made stats interactive
- Fixed short cuts


## [3.0.0] - 2026-5-14

- Complete UI redesign!
- Global Search: Ctrl + Shift + F
- Tags on everything! Help organize your notes, scenes, and more
- Connections: Scenes now understand what Encylopedia entries are related to them
- Writing Activity Tracker: Keep motivate to keep writing!
- New Android widgets
- Rich Text support in Notes, Encylopedia, and Timeline
- Rewritten android text input


## [2.2.0] - 2026-4-26

- Global Search across your entire story, with filters by entity type
- Text Editor improvements
- Import Story from file
- Export Options dialog with configurable export settings
- Focus Mode is now a fullscreen overlay, giving more writing space
- More project statistics
- Android: logs are now saved to disk and shareable as a zip
- Fixed encyclopedia entries not showing tags
- Fixed long project names hiding the menu
- Smoother dialog animations


## [2.1.4] - 2026-2-7

- Fix more Android input issues


## [2.1.3] - 2026-1-24

- Working on Flathub release


## [2.1.2] - 2026-1-17

- Working on Flathub release


## [2.1.1] - 2026-1-15

- Flathub release


## [2.1.0] - 2026-1-13

- Implemented Scene Archiving, never delete a scene again if you don't want!
- Improved mobile touch text selection
- Fixed several crashes
- Improved Client side error messages from networking
- Improved Server Setup error handling
- Sever Admin UI improvements
- Added confirmation dialog when discarding scene buffer
- Syncing protocol improvments: Self Healing on scheme changes


## [2.0.1] - 2026-1-11

Hammer is out of beta!

- Server improvements:
  + Added Community features
  + Added About Page
  + Added Password reset system
  + Security hardening
  + Improved SSL cert handling
- Client: Added sync server info dialog
- Build improvements


## [2.0.0] - 2026-1-10

Hammer is out of beta!

- Server improvements:
  + Added Community features
  + Added About Page
  + Added Password reset system
  + Security hardening
  + Improved SSL cert handling
- Client: Added sync server info dialog
- Build improvements


## [1.14.0] - 2026-1-6

New Features
- Find & Replace in text editor
- Search & Sort for Notes
- Export Backups

Improvements
- New icons throughout the app
- Improved create dialogs for Encyclopedia, Notes, and Events
- Better section headers UI
- Improved sync cancellation with confirmation prompt

Fixes
- Desktop menu fixes
- Removed unsupported languages


## [1.13.2] - 2026-1-3

- The backup system is now implemented on all Clients, not just Desktop
- Added Backup Managment UI to delete or restore from backups
- Improved the Project page for authors on the web
- Minor Text Editor improvements in the Scene Editor
- UI Polish: bettery dialogs, performance improvements, fix snackbars
- Focus Mode:
  + Better use of screen space on small screens
  + Android clients now enable Do Not Disturb when in focus mode
- Fix race condition in FocusMode
- Android keyboard fixes


## [1.13.1] - 2025-12-31

- The backup system is now implemented on all Clients, not just Desktop
- Added Backup Managment UI to delete or restore from backups
- Improved the Project page for authors on the web
- Minor Text Editor improvements in the Scene Editor
- UI Polish: bettery dialogs, performance improvements, fix snackbars
- Focus Mode Improvements:
  + Better use of screen space on small screens
  + Android clients now enable Do Not Disturb when in focus mode
- Fix race condition in FocusMode


## [1.13.0] - 2025-12-30

- The backup system is now implemented on all Clients, not just Desktop
- Added Backup Managment UI to delete or restore from backups
- Improved the Project page for authors on the web
- Minor Text Editor improvements in the Scene Editor
- UI Polish: bettery dialogs, performance improvements, fix snackbars
- Focus Mode Improvements:
  + Better use of screen space on small screens
  + Android clients now enable Do Not Disturb when in focus mode


## [1.12.4] - 2025-12-27

- Added story sharing on the web: publish stories publicly with author pages or share privately
- Redesigned server web UI with user management admin page
- Improved sync error handling for projects with missing IDs
- Fixed many bugs with the Rich Text Editor
- UI improvements: better dialogs, encyclopedia performance, edge-to-edge Android
- Hotfix for syncing issue
- New distributions!


## [1.12.3] - 2025-12-26

- Added story sharing on the web: publish stories publicly with author pages or share privately
- Redesigned server web UI with user management admin page
- Improved sync error handling for projects with missing IDs
- Fixed many bugs with the Rich Text Editor
- UI improvements: better dialogs, encyclopedia performance, edge-to-edge Android
- Hotfix for syncing issue
- New distributions!


## [1.12.2] - 2025-12-26

- Added story sharing on the web: publish stories publicly with author pages or share privately
- Redesigned server web UI with user management admin page
- Improved sync error handling for projects with missing IDs
- Fixed many bugs with the Rich Text Editor
- UI improvements: better dialogs, encyclopedia performance, edge-to-edge Android
- Hotfix for syncing issue
- New distributions!


## [1.12.1] - 2025-12-25

- Added story sharing on the web: publish stories publicly with author pages or share privately
- Redesigned server web UI with user management admin page
- Improved sync error handling for projects with missing IDs
- Fixed many bugs with the Rich Text Editor
- UI improvements: better dialogs, encyclopedia performance, edge-to-edge Android
- Hotfix for syncing issue
- Hotfix client crash


## [1.12.0] - 2025-12-24

  - Added story sharing on the web: publish stories publicly with author pages or share privately
  - Redesigned server web UI with user management admin page
  - Improved sync error handling for projects with missing IDs
  - Fixed many bugs with the Rich Text Editor
  - UI improvements: better dialogs, encyclopedia performance, edge-to-edge Android


## [1.11.1] - 2025-12-21

Client:
- Huge ammount of infrastructure updates
- UI overhaul! Lots of animations and polish on all parts of the UI
- Predictive back and Edge to Edge support on Android
- Drafts: Set the name of the draft when you create it
- TextEditor bug fixes!
- Spell Checker replaced with the system spell checker

Server:
- Complete web-frontend rewrite
  + Regular User's can now log in and view their stories
- Security improvements
- Encryption performance improvements
- Hotfix


## [1.11.0] - 2025-12-20

Client:
- Huge ammount of infrastructure updates
- UI overhaul! Lots of animations and polish on all parts of the UI
- Predictive back and Edge to Edge support on Android
- Drafts: Set the name of the draft when you create it
- TextEditor bug fixes!
- Spell Checker replaced with the system spell checker
Server:
- Complete web-frontend rewrite
  + Regular User's can now log in and view their stories
- Security improvements
- Encryption performance improvements


## [1.10.2] - 2025-6-5

- Updated TextEditor to fix a few bugs


## [1.10.0] - 2025-4-2

- Text Editor 2.0!!
   > This is the begining, it has Experimental Spell Checking. Many more features to come enabled by this.
- Context menu in Scene List can now rename Scenes and Groups
- Added Project Settings menu


## [1.9.2] - 2024-11-2

- Fixed Android minify crashes, the binary is now 60% smaller!


## [1.9.1] - 2024-11-2

- Disable Android obfuscation


## [1.9.0] - 2024-11-1

- Major refactor of the client syncing code
Dozens of bugs squashed and thousands of lines of test code written
- Major UI library update should improve performance


## [1.8.1] - 2024-10-8

- Removed ability to store files in public storage for Android


## [1.8.0] - 2024-10-7

- Major server refactor: All clients must re-authenticate
- Server: User project data is now encrypted at rest
- Feature: Projects can now be renamed
- Android: Project data can be moved to public storage


## [1.7.2] - 2024-8-14

- Fixed Scene syncing for scenes with metadata (outlines and notes)


## [1.7.1] - 2024-6-18

- Tons of under the hood library upgrades
- Should see some what better performance
- Fixed critcal syncing bug on the server side


## [1.7.0] - 2024-1-31

- New Feature: Focus Mode, edit a scene with less UI clutter
- Improved Encyclopedia hashtag search, allow partial tag searching
- Fix dropdown menu not showing selected item
- Fixed Scene editor not closing when scene was deleted
- Fix scene count in Project Home
- Minor UI polish
- DevOps: Greatly improved release process


## [1.6.0] - 2024-01-19

- Added Scene Metadata
- Added Story Outline overview: View your story in outline mode
- Added Font size control in Scene editor
- Encyclopedia Search UI updates
- Android folding device support
- UI polish and tweaks
- Loads of bug and crash fixes

--

_initial release._

