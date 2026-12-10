import com.android.build.api.artifact.SingleArtifact
import com.darkrockstudios.build.VerifyManifestPermissions
import com.darkrockstudios.build.getWearVersionCode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

val RELEASE_STORE_FILE = System.getenv("RELEASE_STORE_FILE") ?: "/"
val RELEASE_STORE_PASSWORD = System.getenv("RELEASE_STORE_PASSWORD") ?: ""
val RELEASE_KEY_ALIAS = System.getenv("RELEASE_KEY_ALIAS") ?: ""
val RELEASE_KEY_PASSWORD = System.getenv("RELEASE_KEY_PASSWORD") ?: ""

// Wear OS 3 is the first release that runs standalone apps like this one.
val WEAR_MIN_SDK = 30

plugins {
	alias(libs.plugins.android.application)
	alias(libs.plugins.kotlin.serialization)
	alias(libs.plugins.compose.compiler)
}

group = "com.darkrockstudios.apps.hammer"
version = libs.versions.app.get()

dependencies {
	implementation(project(":common"))
	implementation(libs.activity.compose)
	implementation(libs.koin.android)
	implementation(libs.decompose.compose)
	implementation(libs.decompose.android)
	implementation(libs.work.runtime.ktx)
	implementation(libs.androidx.datastore)
	implementation(libs.wear.compose.material3)
	implementation(libs.wear.compose.foundation)
	implementation(libs.wear.compose.ui.tooling)
	implementation(libs.wear.input)
	implementation(libs.wear.tiles)
	implementation(libs.wear.protolayout)
	implementation(libs.wear.protolayout.material3)
	implementation(libs.wear.protolayout.expression)
	implementation(libs.wear.complications.datasource)
	implementation(libs.concurrent.futures)
	debugImplementation(libs.wear.tiles.tooling)
	implementation(libs.wear.tiles.tooling.preview)
	implementation(libs.play.services.wearable)
	implementation(libs.coroutines.play.services)
	implementation(libs.lifecycle.process)
	implementation(libs.core.splashscreen)
	debugImplementation(libs.jetbrains.compose.ui.tooling)

	testImplementation(platform(libs.junit.bom))
	testImplementation(libs.bundles.junit.jupiter)
	testRuntimeOnly(libs.junit.platform.launcher)
	testImplementation(libs.coroutines.test)
	testImplementation(libs.koin.test)
	testImplementation(libs.mockk)
	testImplementation(libs.jetbrains.compose.components.resources)
	testImplementation(libs.tomlkt)
	testImplementation(libs.okio.fakefilesystem)
}

android {
	namespace = "com.darkrockstudios.apps.hammer.wear"
	compileSdk {
		version = release(libs.versions.android.sdk.compile.get().toInt()) {
			minorApiLevel = libs.versions.android.sdk.compileMinor.get().toInt()
		}
	}
	defaultConfig {
		// Shares the phone's id so Play lists both under one app and the Data Layer pairs them.
		applicationId = "com.darkrockstudios.apps.hammer.android"
		minSdk = WEAR_MIN_SDK
		targetSdk = libs.versions.android.sdk.target.get().toInt()
		versionCode = getWearVersionCode(libs.versions.app.get())
		versionName = libs.versions.app.get()
	}
	buildFeatures {
		compose = true
		buildConfig = true
	}
	compileOptions {
		sourceCompatibility = JavaVersion.toVersion(libs.versions.jvm.get().toInt())
		targetCompatibility = JavaVersion.toVersion(libs.versions.jvm.get().toInt())
	}
	signingConfigs {
		create("release") {
			keyAlias = RELEASE_KEY_ALIAS
			keyPassword = RELEASE_KEY_PASSWORD
			storeFile = file(RELEASE_STORE_FILE)
			storePassword = RELEASE_STORE_PASSWORD
		}
	}
	buildTypes {
		debug {
			applicationIdSuffix = ".dev"
			versionNameSuffix = "-dev"
		}
		release {
			isMinifyEnabled = true
			isShrinkResources = true

			signingConfig = signingConfigs.getByName("release")

			proguardFiles(
				getDefaultProguardFile("proguard-android-optimize.txt"),
				rootProject.file("proguard-common.pro"),
				file("proguard-rules.pro"),
			)
		}
	}
	testOptions {
		unitTests.isReturnDefaultValues = true
	}
	packaging {
		resources {
			excludes += setOf(
				"/META-INF/{AL2.0,LGPL2.1}",
				"/META-INF/versions/9/previous-compilation-data.bin",
				"/META-INF/LICENSE.md",
				"/META-INF/LICENSE-notice.md"
			)
		}
	}
}

// Every permission the app ships must be declared in its own manifest, so a dependency can't
// quietly add one through the manifest merge.
androidComponents {
	onVariants { variant ->
		val verify = tasks.register<VerifyManifestPermissions>(
			"verify${variant.name.replaceFirstChar { it.uppercase() }}ManifestPermissions"
		) {
			declaredManifest.set(layout.projectDirectory.file("src/main/AndroidManifest.xml"))
			ownPermissionPrefix.set(variant.applicationId.map { "$it." })
			variantName.set(variant.name)
			mergerReport.set(layout.buildDirectory.file("outputs/logs/manifest-merger-${variant.name}-report.txt"))
			rootDirectory.set(rootProject.layout.projectDirectory)
		}
		variant.artifacts.use(verify)
			.wiredWithFiles(VerifyManifestPermissions::mergedManifest, VerifyManifestPermissions::verifiedManifest)
			.toTransform(SingleArtifact.MERGED_MANIFEST)
	}
}

kotlin {
	jvmToolchain(libs.versions.jvm.get().toInt())
	compilerOptions {
		jvmTarget.set(JvmTarget.fromTarget(libs.versions.jvm.get()))
	}
}
