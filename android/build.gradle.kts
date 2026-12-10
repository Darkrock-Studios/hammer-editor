import com.android.build.api.artifact.SingleArtifact
import com.darkrockstudios.build.VerifyManifestPermissions
import com.darkrockstudios.build.getVersionCode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Mirrors the F-Droid detection in settings.gradle.kts. F-Droid builds may declare
// storage permissions (for public-storage projects) that Google Play disallows, so the
// extra permissions live in src/fdroid/AndroidManifest.xml and are only used here.
val isFDroidBuild = project.findProperty("fdroid")?.toString()?.isNotEmpty() == true ||
	System.getenv("FDROID_BUILD") != null
val appManifest = if (isFDroidBuild) "src/fdroid/AndroidManifest.xml" else "src/main/AndroidManifest.xml"

val RELEASE_STORE_FILE = System.getenv("RELEASE_STORE_FILE") ?: "/"
val RELEASE_STORE_PASSWORD = System.getenv("RELEASE_STORE_PASSWORD") ?: ""
val RELEASE_KEY_ALIAS = System.getenv("RELEASE_KEY_ALIAS") ?: ""
val RELEASE_KEY_PASSWORD = System.getenv("RELEASE_KEY_PASSWORD") ?: ""

plugins {
	alias(libs.plugins.android.application)
	alias(libs.plugins.kotlin.serialization)
	alias(libs.plugins.jetbrains.compose)
	alias(libs.plugins.compose.compiler)
	alias(libs.plugins.jetbrains.kover)
	alias(libs.plugins.aboutlibraries.plugin.android)
}

group = "com.darkrockstudios.apps.hammer"
version = libs.versions.app.get()

repositories {
	mavenCentral()
}

dependencies {
	api(project(":composeUi"))
	implementation(project(":plugins:wasmhost"))
	implementation(libs.activity.compose)
	implementation(libs.koin.android)
	implementation(libs.glance)
	implementation(libs.glance.appwidget)
	implementation(libs.glance.material3)
	implementation(libs.androidx.datastore)
	implementation(libs.tomlkt)
	implementation(libs.work.runtime.ktx)
	implementation(libs.material)
	implementation(libs.appcompat)
	implementation(libs.core.splashscreen)
	implementation(libs.multiplatform.settings)

	androidTestImplementation(libs.androidx.junit)
	androidTestImplementation(libs.androidx.junit.ktx)
	androidTestImplementation(libs.core)
	androidTestImplementation(libs.core.ktx)
	androidTestImplementation(libs.androidx.runner)
	androidTestImplementation(libs.jetbrains.compose.ui.test.junit4)
	androidTestUtil(libs.orchestrator)

	implementation(libs.aboutlibraries.core)
	if (!isFDroidBuild) {
		implementation(libs.play.services.wearable)
		implementation(libs.coroutines.play.services)
		implementation(libs.lifecycle.process)
	}
	testImplementation(platform(libs.junit.bom))
	testImplementation(libs.bundles.junit.jupiter)
	testRuntimeOnly(libs.junit.platform.launcher)
	testImplementation(libs.coroutines.test)
	androidTestImplementation(libs.bundles.junit.jupiter)
}

android {
	namespace = "com.darkrockstudios.apps.hammer.android"
	compileSdk {
		version = release(libs.versions.android.sdk.compile.get().toInt()) {
			minorApiLevel = libs.versions.android.sdk.compileMinor.get().toInt()
		}
	}
	defaultConfig {
		applicationId = "com.darkrockstudios.apps.hammer.android"
		minSdk = libs.versions.android.sdk.min.get().toInt()
		targetSdk = libs.versions.android.sdk.target.get().toInt()
		versionCode = getVersionCode(libs.versions.app.get())
		versionName = libs.versions.app.get()

		testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
		vectorDrawables {
			useSupportLibrary = true
		}
	}
	// Wear OS pairing needs Google Play services, which F-Droid builds may not ship.
	if (isFDroidBuild) {
		sourceSets.getByName("main").kotlin.directories.add("src/nogms/kotlin")
	} else {
		sourceSets.getByName("main").kotlin.directories.add("src/gms/kotlin")
		sourceSets.getByName("main").res.directories.add("src/gms/res")
		sourceSets.getByName("test").kotlin.directories.add("src/testGms/kotlin")
	}
	if (isFDroidBuild) {
		// Swap in the manifest that also declares the public-storage permissions.
		sourceSets.getByName("main").manifest.srcFile(appManifest)
		// The dependency metadata blob is encrypted with a Google-only key, so it
		// can't be verified by F-Droid/IzzyOnDroid. Strip it from F-Droid outputs.
		dependenciesInfo {
			includeInApk = false
			includeInBundle = false
		}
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
				file("proguard-rules.pro")
			)
		}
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
			declaredManifest.set(layout.projectDirectory.file(appManifest))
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

aboutLibraries {
	export {
		prettyPrint = true
		excludeFields.addAll("generated")
	}
}