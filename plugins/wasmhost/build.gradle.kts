import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest
import org.jetbrains.kotlin.powerassert.gradle.PowerAssertCompilationFilter

plugins {
	alias(libs.plugins.kotlin.multiplatform)
	alias(libs.plugins.kotlin.serialization)
	alias(libs.plugins.kotlin.powerassert)
	alias(libs.plugins.android.kotlin.multiplatform.library)
	alias(libs.plugins.jetbrains.kover)
}

group = "com.darkrockstudios.apps.hammer"
version = libs.versions.app.get()

kotlin {
	jvmToolchain {
		languageVersion.set(JavaLanguageVersion.of(libs.versions.jvm.get().toInt()))
	}
	android {
		namespace = "com.darkrockstudios.apps.hammer.plugins.wasmhost"
		compileSdk {
			version = release(libs.versions.android.sdk.compile.get().toInt()) {
				minorApiLevel = libs.versions.android.sdk.compileMinor.get().toInt()
			}
		}
		minSdk = libs.versions.android.sdk.min.get().toInt()

		compilerOptions {
			jvmTarget.set(JvmTarget.fromTarget(libs.versions.jvm.get()))
		}

		// The JIT compiles to DEX, so it is tested on a device.
		withDeviceTestBuilder {
			sourceSetTreeName = "test"
		}.configure {
			instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
		}
	}
	jvm("desktop") {
		compilerOptions {
			jvmTarget.set(JvmTarget.fromTarget(libs.versions.jvm.get()))
		}
	}

	iosArm64()
	iosSimulatorArm64()

	applyDefaultHierarchyTemplate()

	sourceSets {
		getByName("commonMain") {
			dependencies {
				api(project(":operations"))
				implementation(libs.chasm)
				// The runtime store and guest heap, to cap the memory GC-language plugins allocate.
				implementation(libs.chasm.core)
				implementation(libs.chasm.gc)
				implementation(libs.tomlkt)
			}
		}
		// One file for both JVM targets, which the default hierarchy gives no source set of their own.
		getByName("desktopMain") { kotlin.srcDir("src/jvmSharedMain/kotlin") }
		getByName("androidMain") {
			kotlin.srcDir("src/jvmSharedMain/kotlin")
			dependencies {
				implementation(libs.chasm.jit)
				implementation(libs.coroutines.core)
			}
		}
		getByName("androidDeviceTest") {
			// The same WAT fixtures and loaders the desktop tests use.
			kotlin.srcDir("src/jvmSharedTest/kotlin")
			resources.srcDir("src/desktopTest/resources")
			dependencies {
				implementation(kotlin("test"))
				implementation(libs.androidx.runner)
				implementation(libs.androidx.junit)
			}
		}
		getByName("commonTest") {
			dependencies {
				implementation(kotlin("test"))
			}
		}
		getByName("desktopTest") {
			kotlin.srcDir("src/jvmSharedTest/kotlin")
			dependencies {
				implementation(libs.bundles.junit.jupiter)
				implementation(libs.coroutines.test)
				implementation(libs.okio.fakefilesystem)
			}
		}
	}
}

@OptIn(ExperimentalKotlinGradlePluginApi::class)
powerAssert {
	functions = listOf(
		"kotlin.assert",
		"kotlin.test.assertTrue",
		"kotlin.test.assertEquals",
		"kotlin.test.assertNull"
	)
	compilationFilter = object : PowerAssertCompilationFilter {
		override fun check(compilation: KotlinCompilation<*>) =
			compilation.defaultSourceSet.name == "desktopTest"
	}
}

// A Kotlin/Wasm plugin holds everything a call allocates until the call returns, and may take up to half
// the heap: the whole-book plugin tests and benchmarks need room.
tasks.withType<Test>().configureEach {
	maxHeapSize = "2g"
}

// Native test binaries have no classpath and start outside the source tree, so they are told where the
// fixtures are. simctl passes on only variables with its prefix, which it strips.
tasks.withType<KotlinNativeSimulatorTest>().configureEach {
	val fixtures = layout.projectDirectory.dir("src/desktopTest/resources/plugins")
	inputs.dir(fixtures).withPathSensitivity(PathSensitivity.RELATIVE)
	environment("SIMCTL_CHILD_HAMMER_TEST_PLUGINS", fixtures.asFile.absolutePath)
}
