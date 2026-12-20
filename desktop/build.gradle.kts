import com.darkrockstudios.build.DistributionChannel
import com.darkrockstudios.build.distributionChannel
import com.darkrockstudios.build.AppImageLayout
import com.darkrockstudios.build.addLauncher
import com.darkrockstudios.build.macAppBundle
import com.darkrockstudios.build.withConsoleSubsystem
import com.darkrockstudios.build.registerLinuxDistributionTasks
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.zip.ZipFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

plugins {
	alias(libs.plugins.kotlin.multiplatform)
	alias(libs.plugins.kotlin.serialization)
	alias(libs.plugins.compose.compiler)
	alias(libs.plugins.jetbrains.compose)
	alias(libs.plugins.jetbrains.kover)
	alias(libs.plugins.aboutlibraries.plugin)
}

group = "com.darkrockstudios.apps.hammer.desktop"
version = libs.versions.app.get()

// -Pchannel=mac-app-store -PbuildNumber=N enables App Store packaging.
val isAppStoreRelease: Boolean = project.distributionChannel() == DistributionChannel.MAC_APP_STORE
val macBuildNumber: String =
	(project.findProperty("buildNumber") as String?) ?: "1"

// Direct-download (GitHub) macOS builds are signed with a Developer ID cert and notarized, or
// Gatekeeper refuses to open them. Signing is opt-in: it only happens on the github channel and
// only when MAC_DEVELOPER_ID_IDENTITY (the full certificate name, from
// `security find-identity -p codesigning`) is set, so local and fork builds still produce an
// unsigned DMG instead of failing for want of a certificate.
val developerIdIdentity: String? =
	System.getenv("MAC_DEVELOPER_ID_IDENTITY")?.takeIf {
		it.isNotBlank() && project.distributionChannel() == DistributionChannel.GITHUB
	}
val isDeveloperIdRelease: Boolean = developerIdIdentity != null

// Keep JNA classes and the pre-bundled libjnidispatch.jnilib at one version.
configurations.all {
	resolutionStrategy {
		force("net.java.dev.jna:jna:5.19.1")
		force("net.java.dev.jna:jna-platform:5.19.1")
	}
}

kotlin {
	jvmToolchain {
		languageVersion.set(JavaLanguageVersion.of(libs.versions.jvm.get().toInt()))
	}
	jvm()
	sourceSets {
		all {
			languageSettings {
				optIn("kotlin.io.encoding.ExperimentalEncodingApi")
				optIn("kotlin.uuid.ExperimentalUuidApi")
			}
		}

		getByName("commonMain") {
			resources.srcDirs("resources")
			dependencies {
				implementation(libs.aboutlibraries.core)
				implementation(libs.multiplatform.settings)
			}
		}
		getByName("jvmMain") {
			dependencies {
				implementation(project(":base"))
				implementation(project(":common"))
				implementation(project(":operations"))
				implementation(project(":composeUi"))
				implementation(project(":plugins:wasmhost"))
				implementation(libs.jetbrains.compose.components.ui.tooling.preview)
				implementation(compose.desktop.currentOs)
				implementation(libs.cairn)
				implementation(libs.clikt)
				implementation(libs.nucleus.darkmode.detector)
				implementation(libs.nucleus.application)
				implementation(libs.nucleus.window.runtime)
				implementation(libs.nucleus.window.material3)
				implementation(libs.nucleus.launcher.windows)
				implementation(libs.nucleus.launcher.linux)
				implementation(libs.nucleus.launcher.macos)
				implementation(libs.nucleus.updater.runtime)
			}
		}
		getByName("jvmTest") {
			dependencies {
				implementation(kotlin("test"))
				implementation(libs.bundles.junit.jupiter)
			}
		}
	}
}

// Pin jpackage's bundled runtime to a Temurin desktopRuntimeJvm rather than
// whichever JVM happens to be running Gradle. Temurin is built against an old
// glibc; a distro's own JDK (Ubuntu 24.04's needs 2.38) would keep the Linux
// packages off Debian 12 and the Raspberry Pi OS built on it. This resolves at
// configuration, so a machine that can neither find nor download Temurin falls
// back to any JDK rather than failing every build that touches :desktop.
val packagingJavaHome: String = run {
	val jvm = JavaLanguageVersion.of(libs.versions.desktopRuntimeJvm.get().toInt())
	val temurin = javaToolchains.launcherFor {
		languageVersion.set(jvm)
		vendor.set(JvmVendorSpec.ADOPTIUM)
	}
	val launcher = runCatching { temurin.get() }.getOrElse { e ->
		logger.warn("No Temurin $jvm toolchain (${e.message}); packages will bundle another JDK and may not run on older glibc.")
		javaToolchains.launcherFor { languageVersion.set(jvm) }.get()
	}
	launcher.metadata.installationPath.asFile.absolutePath
}

// Temurin 25 ships no jmods (JEP 493), and such a JDK cannot link jdk.jlink, or jdk.jpackage on top of it.
val runtimeModules: List<String> = providers.exec {
	commandLine(File(packagingJavaHome, "bin/java").absolutePath, "--list-modules")
}.standardOutput.asText.get().lines()
	.map { it.substringBefore('@').trim() }
	.filter { it.isNotEmpty() && it != "jdk.jlink" && it != "jdk.jpackage" }

// The app's JVM reads this AOT cache, and the training launcher's JVM writes it (see AotCache.kt).
// The jpackage launcher expands environment variables in its .cfg.
// Forward slashes everywhere, Windows included: jpackage takes a backslash in a java option as an escape
// and drops it, which left `$LOCALAPPDATADarkrockStudioshammerCache...` in the .cfg. The JVM reads either.
val aotCacheDir: String = run {
	val os = org.gradle.internal.os.OperatingSystem.current()
	val version = libs.versions.app.get()
	when {
		os.isWindows -> "\$LOCALAPPDATA/DarkrockStudios/hammer/Cache/aot/$version"
		os.isMacOsX -> "\$HOME/Library/Caches/hammer/aot/$version"
		else -> "\$HOME/.cache/hammer/aot/$version"
	}
}
// Also given to the base archive's dump: a module option that differs at run time turns off its module graph.
val nativeAccessArg = "--enable-native-access=ALL-UNNAMED"
val aotCacheArg = "-XX:AOTCache=$aotCacheDir/hammer.aot"
val aotCacheArgs = listOf(aotCacheArg, "-Dhammer.aot.dir=$aotCacheDir")
// The JVM refuses to start with both AOTCache and AOTCacheOutput. Hammer sets where a training run writes.
val aotTrainingArgs = listOf("-XX:AOTCacheOutput=\$HAMMER_AOT_OUTPUT", "-Dhammer.aot.training=true")

// ProGuard, unlike R8, ignores the rules libraries ship in META-INF/proguard and keeps no ServiceLoader
// providers. This collects both from the runtime classpath for the release ProGuard pass.
val proguardLibraryRules = tasks.register("proguardLibraryRules") {
	val runtime = configurations.named("jvmRuntimeClasspath")
	inputs.files(runtime).withPropertyName("jvmRuntimeClasspath").withNormalizer(ClasspathNormalizer::class)
	val outFile = layout.buildDirectory.file("proguard/library-rules.pro")
	outputs.file(outFile)
	doLast {
		val rules = StringBuilder()
		val providers = sortedSetOf<String>()
		runtime.get().files.filter { it.isFile && it.name.endsWith(".jar") }.forEach { jar ->
			ZipFile(jar).use { zip ->
				zip.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
					val text = { zip.getInputStream(entry).bufferedReader().readText() }
					when {
						entry.name.startsWith("META-INF/proguard/") && entry.name.endsWith(".pro") ->
							rules.append("# ${jar.name}: ${entry.name}\n").append(text()).append("\n")
						entry.name.startsWith("META-INF/services/") ->
							text().lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.forEach { providers += it }
					}
				}
			}
		}
		rules.append("# ServiceLoader providers\n")
		providers.forEach { rules.append("-keep class $it { <init>(); }\n") }
		outFile.get().asFile.apply { parentFile.mkdirs() }.writeText(rules.toString())
	}
}

compose.desktop {
	application {
		javaHome = packagingJavaHome
		mainClass = "com.darkrockstudios.apps.hammer.desktop.MainKt"
		nativeDistributions {
			targetFormats(
				TargetFormat.Dmg,
				TargetFormat.Pkg,
				TargetFormat.Msi,
				TargetFormat.Exe,
				TargetFormat.Deb,
				TargetFormat.Rpm
			)
			modules = ArrayList(runtimeModules)
			packageName = "hammer"
			packageVersion = libs.versions.app.get()
			description = "A simple tool for building stories."
			copyright = "© 2025 Adam W. Brown, All rights reserved."
			licenseFile.set(project.file("../LICENSE"))
			outputBaseDir.set(project.layout.buildDirectory.dir("installers"))

			appResourcesRootDir.set(project.layout.buildDirectory.dir("macos-native-libs"))

			windows {
				menuGroup = "Hammer"
				shortcut = true
				console = false
				// Thar be dragons: this is the MSI UpgradeCode every installed copy carries. jpackage
				// derived it from vendor + name; it is pinned so a renamed package or an added vendor
				// can never make a new MSI install beside the old one instead of over it.
				upgradeUuid = "BA26F056-C16C-38AF-BD48-C993BEAFBE7A"

				iconFile.set(project.file("icons/windows.ico"))
			}

			linux {
				shortcut = true

				iconFile.set(project.file("icons/linux.png"))
			}

			macOS {
				bundleID = "com.darkrockstudios.apps.hammer"
				dockName = "Hammer"
				appCategory = "public.app-category.productivity"
				minimumSystemVersion = "12.0"
				appStore = isAppStoreRelease

				iconFile.set(project.file("icons/macos.icns"))

				infoPlist {
					packageBuildVersion = macBuildNumber
					extraKeysRawXml = """
						<key>ITSAppUsesNonExemptEncryption</key>
						<false/>
					""".trimIndent()
				}

				if (isAppStoreRelease) {
					signing {
						sign.set(true)
						// Team Name from `security find-identity -v -p codesigning`.
						identity.set("Adam Brown")
					}
					provisioningProfile.set(project.file("embedded.provisionprofile"))
					runtimeProvisioningProfile.set(project.file("runtime.provisionprofile"))
					entitlementsFile.set(project.file("entitlements.plist"))
					runtimeEntitlementsFile.set(project.file("runtime-entitlements.plist"))
				}

				if (isDeveloperIdRelease) {
					signing {
						sign.set(true)
						// jpackage prepends "Developer ID Application: " (and "Developer ID Installer: "
						// for the pkg), so only the name after the prefix is given.
						identity.set(
							developerIdIdentity!!
								.removePrefix("Developer ID Application: ")
								.removePrefix("Developer ID Installer: ")
						)
					}
					entitlementsFile.set(project.file("entitlements-developer-id.plist"))
					runtimeEntitlementsFile.set(project.file("entitlements-developer-id.plist"))
					// Notarization is requested by the notarizeReleaseDmg task, which the release
					// workflow runs after packageReleaseDmg. All three come from the environment so
					// nothing sensitive lands in the build script or the command line.
					notarization {
						appleID.set(providers.environmentVariable("MAC_NOTARIZATION_APPLE_ID"))
						password.set(providers.environmentVariable("MAC_NOTARIZATION_PASSWORD"))
						teamID.set(providers.environmentVariable("MAC_NOTARIZATION_TEAM_ID"))
					}
				}
			}
		}
		jvmArgs("-Dcompose.application.configure.swing.globals=false")
		// JNA, Skiko, and Nucleus load natives; JDK 24+ warns on every restricted call otherwise.
		jvmArgs(nativeAccessArg)
		// JVM warnings default to stdout, which carries the CLI's and MCP server's output. A missing or
		// stale AOT cache is expected, so its messages are noise.
		jvmArgs("-Xlog:disable", "-Xlog:all=warning:stderr", "-Xlog:aot*=off,cds*=off:stderr")
		// The App Store sandbox kills the training run's launcher and its JVM's helpers, so those builds have no cache.
		if (!isAppStoreRelease) jvmArgs.addAll(aotCacheArgs)
		if (isAppStoreRelease) {
			// Load libjnidispatch.jnilib from Contents/app/resources/, never extract.
			jvmArgs("-Djna.nounpack=true", "-Djna.nosys=true")
			// Lets Nucleus' System.loadLibrary find our pre-bundled signed dylibs
			// instead of falling back to extraction (Gatekeeper blocks that).
			jvmArgs("-Djava.library.path=\$APPDIR/resources")
		} else if (org.gradle.internal.os.OperatingSystem.current().isWindows) {
			// Nucleus tries System.loadLibrary before extracting its own ANGLE, and the default
			// path includes System32 and PATH, where another app's libEGL/libGLESv2 can win and
			// fail Skia's DirectContext at startup. Nothing is bundled here, so it extracts its own.
			jvmArgs("-Djava.library.path=\$APPDIR/resources")
		}

		buildTypes.release.proguard {
			version.set("7.10.0")
			isEnabled.set(true)
			obfuscate.set(true)
			optimize.set(true)
			//joinOutputJars.set(true)
			configurationFiles.from(proguardLibraryRules, "proguard-rules.pro")
		}
	}
}

aboutLibraries {
	export {
		prettyPrint = true
		excludeFields.addAll("generated")
	}
}

registerLinuxDistributionTasks(libs.versions.app.get())

// Pulled from the resolved jars so versions stay in sync with the deps.
val extractMacosNativeLibs = tasks.register("extractMacosNativeLibs") {
	group = "macOS"
	description = "Extract macOS arm64 native libs from JNA + Nucleus jars into resources/macos/"
	onlyIf { org.gradle.internal.os.OperatingSystem.current().isMacOsX }

	val outDir = layout.buildDirectory.dir("macos-native-libs/macos").get().asFile
	outputs.dir(outDir)

	val nativeLibs = listOf(
		Triple("net.java.dev.jna", "jna", "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib"),
		Triple("dev.nucleusframework", "nucleus.launcher-macos", "nucleus/native/darwin-aarch64/libnucleus_launcher_macos.dylib"),
		Triple("dev.nucleusframework", "nucleus.darkmode-detector", "nucleus/native/darwin-aarch64/libnucleus_darkmode.dylib"),
		Triple("dev.nucleusframework", "nucleus.window-core", "nucleus/native/darwin-aarch64/libnucleus_layout_direction.dylib"),
		Triple("dev.nucleusframework", "nucleus.window-runtime", "nucleus/native/darwin-aarch64/libnucleus_tao.dylib"),
		Triple("dev.nucleusframework", "nucleus.window-runtime", "nucleus/native/darwin-aarch64/libnucleus_tao_dnd.dylib"),
		Triple("dev.nucleusframework", "nucleus.window-runtime", "nucleus/native/darwin-aarch64/libnucleus_tao_macos_deco.dylib"),
		Triple("dev.nucleusframework", "nucleus.window-runtime", "nucleus/native/darwin-aarch64/libnucleus_tao_macos_native_view.dylib"),
		Triple("dev.nucleusframework", "nucleus.window-runtime", "nucleus/native/darwin-aarch64/libnucleus_tao_macos_popup.dylib"),
		Triple("dev.nucleusframework", "nucleus.window-runtime", "nucleus/native/darwin-aarch64/libnucleus_tao_metal.dylib"),
	)

	val runtime = configurations.named("jvmRuntimeClasspath")
	inputs.files(runtime).withPropertyName("jvmRuntimeClasspath")
		.withPathSensitivity(PathSensitivity.RELATIVE)

	doLast {
		outDir.mkdirs()
		val artifacts = runtime.get().resolvedConfiguration.resolvedArtifacts
		nativeLibs.forEach { (group, artifact, entry) ->
			val jar = artifacts.firstOrNull {
				it.moduleVersion.id.group == group && it.moduleVersion.id.name == artifact
			}?.file ?: error("$group:$artifact not found on jvmRuntimeClasspath")
			val outFile = outDir.resolve(entry.substringAfterLast('/'))
			ZipFile(jar).use { zip ->
				val ze = zip.getEntry(entry) ?: error("$entry not found in ${jar.name}")
				outFile.outputStream().use { out -> zip.getInputStream(ze).copyTo(out) }
			}
			logger.lifecycle("Extracted ${outFile.name} from ${jar.name}")
		}
	}
}
// Compile the Objective-C bookmark helper used by sandboxed App Store builds
// to persist user-selected directory access across relaunches (App Review
// 2.4.5(i)). Lives in macos-native/ and ships next to the other dylibs so
// signMacAppResources picks it up.
val compileMacosBookmarksLib = tasks.register("compileMacosBookmarksLib") {
	group = "macOS"
	description = "Compile libhammer_bookmarks.dylib (security-scoped bookmark helper)"
	// Non-AppStore builds bundling the dylib would trip SandboxStartup's
	// picker without holding the bookmarks.app-scope entitlement.
	onlyIf { isAppStoreRelease && org.gradle.internal.os.OperatingSystem.current().isMacOsX }

	val src = project.file("macos-native/HammerBookmarks.m")
	val outDir = layout.buildDirectory.dir("macos-native-libs/macos").get().asFile
	val outFile = outDir.resolve("libhammer_bookmarks.dylib")

	// Declared as an input so a flags-only edit — another framework, a version-min
	// bump — reruns the task instead of leaving a stale dylib UP-TO-DATE for
	// signMacAppResources to sign into the bundle. The absolute -o and source
	// paths stay out of it; inputs.file/outputs.file already cover those, and
	// baking them in would make the fingerprint machine-specific.
	val clangArgs = listOf(
		"-dynamiclib",
		"-fobjc-arc",
		"-O2",
		"-arch", "arm64",
		"-mmacosx-version-min=12.0",
		"-framework", "Foundation",
		// AppKit backs the first-run folder picker and its alerts, which
		// must be native — AWT would claim NSApp and wedge the Tao loop.
		"-framework", "AppKit",
		"-install_name", "@rpath/libhammer_bookmarks.dylib",
	)

	inputs.file(src).withPropertyName("source").withPathSensitivity(PathSensitivity.RELATIVE)
	inputs.property("clangArgs", clangArgs)
	outputs.file(outFile)

	val execOps = project.providers
	doLast {
		outDir.mkdirs()
		execOps.exec {
			executable = "clang"
			args(clangArgs + listOf("-o", outFile.absolutePath, src.absolutePath))
		}.result.get()
		logger.lifecycle("Compiled ${outFile.name}")
	}
}
// Compose does not rerun these when javaHome moves to another JDK of the same version, so an
// existing build would keep bundling the old runtime.
tasks.matching { it.name == "checkRuntime" || it.name == "createRuntimeImage" }.configureEach {
	inputs.property("packagingJavaHome", packagingJavaHome)
}
// Compose strips the runtime's bin/java, but the training run's JVM starts it at exit to assemble the AOT
// cache. It also dumps the JDK's base class data archive, used by runs without an AOT cache, which jlink's
// --generate-cds-archive would do with the stripped one. jpackage refuses an App Store runtime with a bin
// folder, and those builds train no cache, so there it goes once the archives are dumped.
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask>().configureEach {
	val execOps = project.providers
	val isWindows = org.gradle.internal.os.OperatingSystem.current().isWindows
	val javaExe = if (isWindows) "bin/java.exe" else "bin/java"
	// Where the JVM library, and the archives beside it, live.
	val vmDir = if (isWindows) "bin/server" else "lib/server"
	doLast {
		val image = destinationDir.get().asFile
		val java = image.resolve(javaExe)
		File(packagingJavaHome, javaExe).copyTo(java, overwrite = true)
		java.setExecutable(true, false)
		fun dump(vararg options: String) {
			execOps.exec { commandLine(java.absolutePath, nativeAccessArg, *options, "-Xshare:dump") }.result.get()
		}
		dump()
		// Used when the default heap is too large for compressed oops (machines with 128 GB or more).
		dump("-XX:-UseCompressedOops", "-XX:SharedArchiveFile=${image.resolve("$vmDir/classes_nocoops.jsa").absolutePath}")
		if (isAppStoreRelease) image.resolve("bin").deleteRecursively()
	}
}
// Nothing expands $HOME outside the jpackage launcher.
tasks.withType<JavaExec>().configureEach {
	doFirst { jvmArgs = jvmArgs.orEmpty().filterNot { it in aotCacheArgs } }
}
// ProGuard reads JDK classes from jmods, which Temurin 25 lacks; the code targets the toolchain's API anyway.
// Set late because Compose sets javaHome in its own afterEvaluate.
afterEvaluate {
	val jvm = JavaLanguageVersion.of(libs.versions.jvm.get().toInt())
	val proguardJavaHome = runCatching {
		javaToolchains.launcherFor { languageVersion.set(jvm); vendor.set(JvmVendorSpec.ADOPTIUM) }.get()
	}.getOrElse { javaToolchains.launcherFor { languageVersion.set(jvm) }.get() }
		.metadata.installationPath.asFile.absolutePath
	tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractProguardTask>().configureEach {
		javaHome.set(proguardJavaHome)
	}
}
// Linux jpackage launchers before JDK 27 often segfault at startup with a classpath as long as ours
// (JDK-8380085). The launcher comes from the JDK running jpackage; the bundled runtime stays on
// desktopRuntimeJvm. Temurin, for the same glibc reason as packagingJavaHome.
if (org.gradle.internal.os.OperatingSystem.current().isLinux) {
	val jpackageJavaHome = javaToolchains.launcherFor {
		languageVersion.set(JavaLanguageVersion.of(libs.versions.linuxJpackageJvm.get().toInt()))
		vendor.set(JvmVendorSpec.ADOPTIUM)
	}.map { it.metadata.installationPath.asFile.absolutePath }
	afterEvaluate {
		tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>().configureEach {
			javaHome.set(jpackageJavaHome)
			inputs.property("jpackageJavaHome", jpackageJavaHome)
		}
	}
}
tasks.matching { it.name == "prepareAppResources" }.configureEach {
	dependsOn(extractMacosNativeLibs, compileMacosBookmarksLib)
}

// Any quarantine xattr on bundled files trips App Store validation.
val unquarantineMacApp = tasks.register("unquarantineMacApp") {
	group = "macOS"
	description = "Remove com.apple.quarantine xattr from the built .app before signing"
	onlyIf { org.gradle.internal.os.OperatingSystem.current().isMacOsX }
	dependsOn("createReleaseDistributable")
	val appDir = layout.buildDirectory.dir("installers/main-release/app")
	val execOps = project.providers
	doLast {
		val app = macAppBundle(appDir.get().asFile)
		// xattr -d has exited 1 on GitHub's macOS runners for reasons its swallowed output never
		// showed, so its exit code is not trusted; the listing below is. -s acts on symlinks
		// themselves instead of following them.
		val delete = execOps.exec {
			executable = "xattr"
			args("-drs", "com.apple.quarantine", app.absolutePath)
			isIgnoreExitValue = true
		}
		val deleteExit = delete.result.get().exitValue
		if (deleteExit != 0) {
			logger.warn("xattr -d exited $deleteExit: ${delete.standardError.asText.get().trim()}")
		}
		// Lists "<path>: <name>" for every attribute, zero-length ones included, and exits
		// non-zero if any file cannot be read; find -xattrname treats both as a non-match.
		val list = execOps.exec {
			executable = "xattr"
			args("-rs", app.absolutePath)
			isIgnoreExitValue = true
		}
		val listExit = list.result.get().exitValue
		if (listExit != 0) {
			error("Could not check ${app.name} for quarantine (xattr exited $listExit): ${list.standardError.asText.get().trim()}")
		}
		val remaining = list.standardOutput.asText.get().lines()
			.filter { it.endsWith(": com.apple.quarantine") }
		if (remaining.isNotEmpty()) {
			error("Quarantine attribute still set on:\n${remaining.joinToString("\n")}")
		}
	}
}
// Compose Desktop doesn't sign files under Contents/app/resources/ — they
// end up adhoc-signed and fail App Store validation (ITMS-90238).
val signMacAppResources = tasks.register("signMacAppResources") {
	group = "macOS"
	description = "Re-sign Mach-O files under Contents/app/resources/ and re-seal the bundle"
	onlyIf { (isAppStoreRelease || isDeveloperIdRelease) && org.gradle.internal.os.OperatingSystem.current().isMacOsX }
	dependsOn(unquarantineMacApp)
	val appDir = layout.buildDirectory.dir("installers/main-release/app")
	// Developer ID builds are unsandboxed and carry no provisioning profile, so they need their
	// own entitlements; reusing the App Store ones would fail notarization.
	val appEntitlements = project.file(if (isDeveloperIdRelease) "entitlements-developer-id.plist" else "entitlements.plist")
	val runtimeEntitlements = project.file(if (isDeveloperIdRelease) "entitlements-developer-id.plist" else "runtime-entitlements.plist")
	val signingIdentity = developerIdIdentity?.let {
		"Developer ID Application: " + it.removePrefix("Developer ID Application: ")
	} ?: "3rd Party Mac Developer Application: Adam Brown (8P3G3HT4J5)"
	val execOps = project.providers
	doLast {
		val app = macAppBundle(appDir.get().asFile)
		fun codesign(file: File, entitlements: File) {
			execOps.exec {
				executable = "codesign"
				args(
					"--force",
					"--options", "runtime",
					"--timestamp",
					"--entitlements", entitlements.absolutePath,
					"--sign", signingIdentity,
					file.absolutePath
				)
			}.result.get()
		}
		val resourcesDir = app.resolve("Contents/app/resources")
		if (resourcesDir.isDirectory) {
			resourcesDir.walkTopDown().filter {
				it.isFile && (it.name.endsWith(".dylib") ||
					it.name.endsWith(".jnilib") ||
					it.name.endsWith(".so"))
			}.forEach { f ->
				logger.lifecycle("Re-signing ${f.relativeTo(app)}")
				codesign(f, runtimeEntitlements)
			}
		}
		// Re-seal the outermost bundle (no --deep) to pick up the new hashes.
		logger.lifecycle("Re-sealing ${app.name}")
		codesign(app, appEntitlements)
	}
}
// jpackage gives the app one launcher. The AOT cache's training run gets a hidden second one, except in
// the App Store build, which has no cache, and on Windows, where a GUI launcher shows no output in a
// terminal, the command line gets a console twin.
// The installers and the MSIX are built from this app image.
tasks.matching { it.name == "createDistributable" || it.name == "createReleaseDistributable" }.configureEach {
	doLast {
		val os = org.gradle.internal.os.OperatingSystem.current()
		val variant = if (name == "createReleaseDistributable") "main-release" else "main"
		val appDir = project.layout.buildDirectory.dir("installers/$variant/app").get().asFile
		val appImage = if (os.isMacOsX) macAppBundle(appDir) else appDir.resolve("hammer")
		val layout = when {
			os.isWindows -> AppImageLayout.Windows
			os.isMacOsX -> AppImageLayout.MacOs
			else -> AppImageLayout.Linux
		}
		if (!isAppStoreRelease) {
			addLauncher(appImage, layout, launcher = "hammer", name = "hammer-train") { option ->
				if (option == aotCacheArg) aotTrainingArgs else listOf(option)
			}
		}
		if (os.isWindows) addLauncher(appImage, layout, launcher = "hammer", name = "hammer-cli", binary = ::withConsoleSubsystem)
	}
}

// Workaround for https://bugs.openjdk.org/browse/JDK-8356048: jpackage replaces the custom icon
// with its default Duke icon when it builds a deb or rpm from an app image, even with --icon, and
// jpackage 27 ignores a <launcher>.png in the resource dir too. It runs a post-image script after
// writing its icon, so the script copies ours back.
// TODO Remove this and prepareLinuxPackageResources once the JDK we package with fixes that bug.
val linuxPackageResourcesDir = project.layout.buildDirectory.dir("jpackage-linux-resources")
val prepareLinuxPackageResources by tasks.registering {
	val icon = project.file("icons/linux.png").absolutePath.replace("'", "'\\''")
	val script = linuxPackageResourcesDir.map { it.file("hammer-post-image.sh") }
	inputs.property("icon", icon)
	outputs.file(script)
	doLast {
		script.get().asFile.writeText("cp '$icon' \"\$JpAppImageDir/opt/hammer/lib/hammer.png\"\n")
	}
}

tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>().matching {
	it.name.startsWith("package") && (it.name.endsWith("Deb") || it.name.endsWith("Rpm"))
}.configureEach {
	inputs.files(prepareLinuxPackageResources).withPropertyName("linuxPackageResources")
	freeArgs.addAll("--resource-dir", linuxPackageResourcesDir.get().asFile.absolutePath)
	// Compose passes linux.rpmLicenseType to deb builds too, which jpackage 27 rejects.
	if (name.endsWith("Rpm")) freeArgs.addAll("--linux-rpm-license-type", "MIT")
}

tasks.matching { it.name == "packageReleasePkg" }.configureEach {
	dependsOn(signMacAppResources)
}

// jpackage lists macOS 10.11 as an allowed OS version beside the configured minimum. App Store
// Connect rejects that (90264): the lowest allowed version must equal LSMinimumSystemVersion.
// The pkg is rewritten without that entry and signed again with the installer certificate.
val fixMacPkgMinimumSystemVersion = tasks.register("fixMacPkgMinimumSystemVersion") {
	group = "macOS"
	description = "Remove jpackage's macOS 10.11 allowed-os-versions entry from the App Store pkg"
	// A finalizer runs even when packaging failed, and the output directory may hold an older pkg.
	onlyIf {
		val packaging = tasks.named("packageReleasePkg").get().state
		isAppStoreRelease && org.gradle.internal.os.OperatingSystem.current().isMacOsX &&
			packaging.executed && packaging.failure == null
	}
	val pkgDir = layout.buildDirectory.dir("installers/main-release/pkg")
	val workDir = layout.buildDirectory.dir("tmp/fixMacPkgMinimumSystemVersion")
	val installerIdentity = "3rd Party Mac Developer Installer: Adam Brown (8P3G3HT4J5)"
	val execOps = project.providers
	doLast {
		val pkg = pkgDir.get().asFile.listFiles { f -> f.name.endsWith(".pkg") }?.firstOrNull()
			?: error("No .pkg found in ${pkgDir.get().asFile}")
		val work = workDir.get().asFile.apply { deleteRecursively(); mkdirs() }
		val expanded = work.resolve("expanded")
		execOps.exec { executable = "pkgutil"; args("--expand", pkg.absolutePath, expanded.absolutePath) }.result.get()
		val distribution = expanded.resolve("Distribution")
		val original = distribution.readText()
		val fixed = original.lines().filterNot { it.contains("""<os-version min="10.11"""") }.joinToString("\n")
		if (fixed == original) {
			logger.lifecycle("${pkg.name} declares no macOS 10.11 entry, leaving it as built")
			return@doLast
		}
		distribution.writeText(fixed)
		val unsigned = work.resolve("unsigned.pkg")
		val signed = work.resolve("signed.pkg")
		execOps.exec { executable = "pkgutil"; args("--flatten", expanded.absolutePath, unsigned.absolutePath) }.result.get()
		execOps.exec {
			executable = "productsign"
			args("--sign", installerIdentity, unsigned.absolutePath, signed.absolutePath)
		}.result.get()
		Files.move(signed.toPath(), pkg.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
		logger.lifecycle("Removed the macOS 10.11 entry from ${pkg.name}")
	}
}

tasks.matching { it.name == "packageReleasePkg" }.configureEach {
	finalizedBy(fixMacPkgMinimumSystemVersion)
}

// The Developer ID DMG is packaged from the same app image, whose resources jpackage leaves
// ad-hoc signed, which notarization rejects. Only wired up when signing is on, so an unsigned
// local DMG build does not start running the quarantine check.
if (isDeveloperIdRelease) {
	tasks.matching { it.name == "packageReleaseDmg" }.configureEach {
		dependsOn(signMacAppResources)
	}
}

// MSIX packaging task for Windows Store
tasks.register("packageMsix") {
	group = "distribution"
	description = "Creates an MSIX package for Microsoft Store submission"

	// Only run on Windows
	onlyIf {
		org.gradle.internal.os.OperatingSystem.current().isWindows
	}

	// Depend on the distributable being created first
	dependsOn("createDistributable")

	doLast {
		val appVersion = libs.versions.app.get()
		val msixVersion = "$appVersion.0" // MSIX requires 4-part version

		val buildDir = project.layout.buildDirectory.get().asFile
		val distributableDir = buildDir.resolve("installers/main/app/hammer")
		val msixDir = project.rootDir.resolve("msix")
		val outputMsix = buildDir.resolve("installers/Hammer-${appVersion}.msix")

		// Copy manifest
		println("Copying AppxManifest.xml...")
		val manifestSrc = msixDir.resolve("AppxManifest.xml")
		val manifestDst = distributableDir.resolve("AppxManifest.xml")
		manifestSrc.copyTo(manifestDst, overwrite = true)

		// Update version in manifest (only in Identity element)
		println("Updating version to $msixVersion...")
		val manifestContent = manifestDst.readText()
		val updatedManifest = manifestContent.replace(
			Regex("""(<Identity[^>]*Version=")[\d\.]+""""),
			"$1$msixVersion\""
		)
		manifestDst.writeText(updatedManifest)

		// Copy assets
		println("Copying Assets...")
		val assetsSrc = msixDir.resolve("Assets")
		val assetsDst = distributableDir.resolve("Assets")
		assetsSrc.copyRecursively(assetsDst, overwrite = true)

		// Find makeappx.exe
		val makeappxPath = findMakeAppx()
		if (makeappxPath == null) {
			throw GradleException(
				"makeappx.exe not found. Please install Windows SDK.\n" +
				"Download from: https://developer.microsoft.com/en-us/windows/downloads/windows-sdk/"
			)
		}

		println("Packaging MSIX with makeappx...")
		val pack = project.providers.exec {
			commandLine(
				makeappxPath,
				"pack",
				"/d", distributableDir.absolutePath,
				"/p", outputMsix.absolutePath,
				"/o"
			)
			isIgnoreExitValue = true
		}
		val result = pack.result.get()

		if (result.exitValue == 0) {
			println("✓ MSIX package created successfully!")
			println("  Location: ${outputMsix.absolutePath}")
			println("  Size: ${String.format("%.2f MB", outputMsix.length() / 1024.0 / 1024.0)}")
			println("\nReady for Microsoft Store submission!")
		} else {
			// makeappx explains a rejection on stdout or stderr, and exits non-zero without saying more.
			val topLevel = distributableDir.listFiles()?.map { it.name }?.sorted()?.joinToString(", ")
			throw GradleException(
				"Failed to create MSIX package (makeappx exited ${result.exitValue})\n" +
					"stdout:\n${pack.standardOutput.asText.get().trim()}\n" +
					"stderr:\n${pack.standardError.asText.get().trim()}\n" +
					"Package root holds: $topLevel"
			)
		}
	}
}

fun findMakeAppx(): String? {
	val searchPaths = listOf(
		"C:\\Program Files (x86)\\Windows Kits\\10\\bin",
		"C:\\Program Files (x86)\\Windows Kits\\10\\App Certification Kit"
	)

	// Prefer x64 over x86/arm/arm64 — walk() ordering is filesystem-dependent
	// and on some runners the arm64 copy is encountered first.
	val archPriority = listOf("x64", "x86", "arm", "arm64")

	val candidates = mutableListOf<java.io.File>()
	for (basePath in searchPaths) {
		val baseDir = file(basePath)
		if (baseDir.exists()) {
			baseDir.walk().forEach { f ->
				if (f.name == "makeappx.exe") {
					candidates += f
				}
			}
		}
	}

	return candidates
		.sortedBy { f ->
			val arch = f.parentFile?.name?.lowercase() ?: ""
			archPriority.indexOf(arch).let { if (it == -1) Int.MAX_VALUE else it }
		}
		.firstOrNull()
		?.absolutePath
}

