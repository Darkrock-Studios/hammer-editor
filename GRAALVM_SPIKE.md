# GraalVM native image spike

`:desktopGraal` builds the existing desktop app as a GraalVM native image. It depends on `:desktop` and applies only the
Nucleus Gradle plugin, so the shipping build is unchanged. No app code changed.

Rebuilt on develop after the Nucleus packaging merge (4.1.1, Nucleus 3.0.12) with no new metadata needed.

## Build and run

Needs `gcc` and `patchelf` on the PATH. Nucleus downloads GraalVM Community itself, into `~/.gradle/nucleus/graalvm`.

    ./gradlew :desktopGraal:createGraalvmNativeDistributable
    desktopGraal/build/compose/binaries/main/graalvm-app/hammer/hammer --dev

The image step takes about 1.5 min and 11.5 GB of RAM (32 threads); the whole build 2 to 3 min. Without `patchelf` it
fails only at the end, in `fixGraalvmRpath`; a Gradle daemon started before it was on the PATH does not see it.

An AppImage made from that folder, laid out as in `buildDistAppImage`, works and is 86 MB (`AppRun` links to `usr/hammer`).

## What needed fixing

- Command line exports crashed loading Skiko: Nucleus sets the library paths in `nucleusApplication`, which the CLI never reaches. `GraalMain.kt` does it first.
- PDF export: the JDK's JPEG reader needed JNI metadata.
- Spell check crashed the app: PlatformSpellCheckerKt's JNA `HunspellLibrary` needed proxy metadata. Better shipped in that library.
- `LibC` in `Utf8Locale.kt` is the same kind of JNA proxy, registered as a precaution.

## Checked (Linux x64, GNOME Wayland)

Project list, home, scene tree, editor and typing, notes, encyclopedia, timeline, spell check with suggestions, all five
exports, and installing and running a WebAssembly plugin (bare-markdown). On 4.1.1, from an AppImage on a virtual X11
display: all of these but the plugin, plus a WebP image re-encoded as PNG in a DOCX.

Not checked: sync, login and other networking, the updater, audio, image import, file dialogs, installers, macOS, Windows, arm64.

## Traps

- The image ignores `JAVA_TOOL_OPTIONS`, and `user.home` comes from the password database, not `HOME`. Pass `-Duser.home=...` as an argument when testing.
- A missing metadata entry only shows when that code runs, so every feature needs exercising.

## Numbers

From before the packaging merge. Medians of 5, same machine and session. JVM is the installed 4.0.3. GraalVM and the JVM app include a fixed 0.6 s splash before the list.

| | compose-native | bitsycore | GraalVM | JVM 4.0.3 |
|---|---|---|---|---|
| Launch, window appears | 0.29 s | 0.26 s | 0.49 s | 1.47 s |
| Launch, project list visible | 0.33 s | 0.29 s | 1.11 s | 2.12 s |
| Cold launch, list visible | 0.52 s | 0.44 s | 1.34 s | 2.43 s |
| First scene, time to react | 65 ms | not measured | 32 ms | 205 ms |
| Memory, project list | 172 MB | 171 MB | 209 MB | 388 MB |
| Memory, project open | 186 MB | 233 MB | 255 MB | 476 MB |
| Installed | 129 MB | 146 MB | 259 MB | 268 MB |
| Compressed (xz) | 27 MB | 32 MB | 67 MB | 113 MB |
