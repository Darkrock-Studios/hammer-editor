import dev.nucleusframework.desktop.application.dsl.NativeImageOptimization

plugins {
	alias(libs.plugins.kotlin.jvm)
	alias(libs.plugins.nucleus)
}

group = "com.darkrockstudios.apps.hammer.desktop.graal"
version = libs.versions.app.get()

// Same pins as :desktop.
configurations.all {
	resolutionStrategy {
		force("net.java.dev.jna:jna:5.19.1")
		force("net.java.dev.jna:jna-platform:5.19.1")
	}
}

dependencies {
	implementation(project(":desktop"))
	implementation("dev.nucleusframework:nucleus.graalvm-runtime:${libs.versions.nucleus.get()}")
}

nucleus.application {
	nucleusOptimization = true
	mainClass = "com.darkrockstudios.apps.hammer.desktop.graal.GraalMainKt"
	jvmArgs("-Dcompose.application.configure.swing.globals=false")
	nativeDistributions {
		packageName = "hammer"
		packageVersion = libs.versions.app.get()
	}
	graalvm {
		isEnabled = true
		imageName = "hammer"
		optimization = NativeImageOptimization.LEVEL_2
	}
}
