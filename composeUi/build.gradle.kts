import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
	alias(libs.plugins.kotlin.multiplatform)
	alias(libs.plugins.kotlin.serialization)
	alias(libs.plugins.compose.compiler)
	alias(libs.plugins.jetbrains.compose)
	alias(libs.plugins.android.kotlin.multiplatform.library)
	alias(libs.plugins.jetbrains.kover)
	//alias(libs.plugins.compose.report.generator)
	alias(libs.plugins.composeai.preview)
}

group = "com.darkrockstudios.apps.hammer.composeui"
version = libs.versions.app.get()

kotlin {
	jvmToolchain {
		languageVersion.set(JavaLanguageVersion.of(libs.versions.jvm.get().toInt()))
	}
	android {
		namespace = "com.darkrockstudios.apps.hammer.composeui"
		compileSdk {
			version = release(libs.versions.android.sdk.compile.get().toInt()) {
				minorApiLevel = libs.versions.android.sdk.compileMinor.get().toInt()
			}
		}
		minSdk = libs.versions.android.sdk.min.get().toInt()

		androidResources {
			enable = true
		}

		compilerOptions {
			jvmTarget.set(JvmTarget.fromTarget(libs.versions.jvm.get()))
		}
	}
	jvm("desktop") {
		compilerOptions {
			jvmTarget.set(JvmTarget.fromTarget(libs.versions.jvm.get()))
		}
	}

	listOf(
		iosArm64(),
		iosSimulatorArm64()
	).forEach { iosTarget ->
		iosTarget.binaries.framework {
			baseName = "Hammer"
			// libbacktrace gives Kotlin/Native crashes file/line numbers in stack traces.
			binaryOption("sourceInfoType", "libbacktrace")
			export(project.dependencies.project(":common"))
			export(libs.decompose)
			export(libs.essenty.lifecycle)
			export(libs.coroutines.core)
			export(libs.napier)
		}
	}

	applyDefaultHierarchyTemplate()

	sourceSets {
		all {
			languageSettings {
				optIn("kotlin.io.encoding.ExperimentalEncodingApi")
				optIn("kotlin.uuid.ExperimentalUuidApi")
				optIn("com.arkivanov.decompose.ExperimentalDecomposeApi")
				optIn("androidx.compose.animation.ExperimentalSharedTransitionApi")
			}
		}

		getByName("commonMain") {
			dependencies {
				api(project(":common"))
				api(project(":operations"))
				implementation(project(":plugins:wasmhost"))
				implementation(libs.kotlinx.atomicfu)
				api(libs.jetbrains.compose.runtime)
				api(libs.jetbrains.compose.components.resources)
				api(libs.jetbrains.compose.ui.tooling.preview)
				api(libs.jetbrains.compose.foundation)
				api(libs.jetbrains.compose.material)
				api(libs.jetbrains.compose.material3)
				api(libs.jetbrains.compose.animation)
				api(libs.jetbrains.compose.animation.graphics)
				api(libs.jetbrains.compose.material.icons.extended)
				api(libs.jetbrains.compose.ui.util)
				api(libs.jetbrains.compose.ui.text)
				api(libs.jetbrains.compose.ui.backhandler)
				api(libs.decompose.compose)
				api(libs.decompose.compose.experimental)
				api(libs.koin.compose)
				api(libs.filekit.dialogs.compose)
				api(libs.coil.compose)
				api(libs.coil.svg)
				implementation(libs.telephoto.zoomable)
				api(libs.kmpalette.core)
				api(libs.kmpalette.extensions.file)
				implementation(libs.colorpicker.compose)
				implementation(libs.material.kolor)
				implementation(libs.cairn)
				implementation(libs.aboutlibraries.core)
				implementation(libs.aboutlibraries.compose)
				implementation(libs.compose.texteditor)
				implementation(libs.compose.texteditor.markdown)
				implementation(libs.compose.texteditor.find)
				implementation(libs.compose.texteditor.spellcheck)
				implementation(libs.platform.spellcheckerkt)
			}
		}
		getByName("commonTest") {
			dependencies {
				implementation(kotlin("test"))
				implementation(libs.okio.fakefilesystem)
				implementation(libs.kotlin.reflect)
			}
		}
		getByName("androidMain") {
			dependencies {
				api(libs.jetbrains.compose.ui.tooling)
				implementation(libs.androidx.window)
				implementation(libs.activity.compose)
				implementation(libs.moko.permissions.compose)
			}
		}
		getByName("desktopMain") {
			dependencies {
				api(libs.jetbrains.compose.ui.tooling)
				implementation(compose.desktop.currentOs)
			}
		}

		getByName("desktopTest") {
			dependencies {
				implementation(libs.junit.jupiter)
				runtimeOnly(libs.junit.vintage.engine)
				implementation(libs.mockk)
				implementation(libs.jetbrains.compose.ui.test.junit4)
				// Plugin settings tests build the settings store's Koin module.
				implementation(libs.tomlkt)
			}
		}
	}
}

// Strings for the UI halves of in-tree plugins. The app's own strings live in :common.
compose.resources {
	packageOfResClass = "com.darkrockstudios.apps.hammer.composeui.resources"
}

composeCompiler {
	if (providers.gradleProperty("composeCompilerReports").orNull == "true") {
		reportsDestination = layout.buildDirectory.dir("compose_compiler/reports")
		metricsDestination = layout.buildDirectory.dir("compose_compiler/metrics")
	}
}

kover {
	reports {
		filters {
			includes {
				packages("com.darkrockstudios.apps.hammer.*")
			}
		}
	}
}

tasks.named<Test>("desktopTest") {
	testLogging.exceptionFormat = TestExceptionFormat.FULL
}

apply(from = "crowdin-screenshots.gradle.kts")

tasks.register<Test>("renderScreenGallery") {
	group = "documentation"
	description = "Render every major screen (phone + tablet, light + dark) to build/screen-gallery/index.html."
	val desktopTest = tasks.named<Test>("desktopTest").get()
	testClassesDirs = desktopTest.testClassesDirs
	classpath = desktopTest.classpath
	useJUnitPlatform()
	filter.includeTestsMatching("*.ScreenGalleryTest")
	systemProperty("hammer.screenGallery", "true")
	systemProperty("hammer.screenGallery.outDir", layout.buildDirectory.dir("screen-gallery").get().asFile.absolutePath)
	providers.gradleProperty("galleryOnly").orNull?.let { systemProperty("hammer.screenGallery.only", it) }
	testLogging.showStandardStreams = true
	outputs.upToDateWhen { false }
}