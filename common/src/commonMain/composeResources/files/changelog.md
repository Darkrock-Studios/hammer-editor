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
