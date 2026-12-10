package com.darkrockstudios.build

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import java.io.File
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
private const val TOOLS_NS = "http://schemas.android.com/tools"
private val PERMISSION_TAGS = listOf("uses-permission", "uses-permission-sdk-23")

data class ManifestPermission(
	val tag: String,
	val name: String,
	val maxSdkVersion: String?,
) {
	override fun toString(): String = buildString {
		append("<$tag android:name=\"$name\"")
		if (maxSdkVersion != null) append(" android:maxSdkVersion=\"$maxSdkVersion\"")
		append("/>")
	}
}

/** Permissions a manifest requests, leaving out ones it strips with tools:node="remove". */
fun readManifestPermissions(manifest: InputStream): Set<ManifestPermission> {
	val factory = DocumentBuilderFactory.newInstance().apply {
		isNamespaceAware = true
		setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
	}
	val root = factory.newDocumentBuilder().parse(manifest).documentElement
	return PERMISSION_TAGS.flatMap { tag ->
		val nodes = root.getElementsByTagName(tag)
		(0 until nodes.length).map { nodes.item(it) as Element }
			.filter { it.parentNode == root }
			.filter { it.getAttributeNS(TOOLS_NS, "node") != "remove" }
			.map { element ->
				ManifestPermission(
					tag = tag,
					name = element.getAttributeNS(ANDROID_NS, "name"),
					maxSdkVersion = element.getAttributeNS(ANDROID_NS, "maxSdkVersion").ifEmpty { null },
				)
			}
	}.toSet()
}

/**
 * Permissions in [merged] that [declared] does not request in the same form. Permissions under
 * [ownPermissionPrefix] are the app's own (such as androidx.core's
 * DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION) and grant nothing outside it.
 */
fun undeclaredPermissions(
	merged: Set<ManifestPermission>,
	declared: Set<ManifestPermission>,
	ownPermissionPrefix: String,
): List<ManifestPermission> {
	return merged
		.filterNot { it.name.startsWith(ownPermissionPrefix) }
		.filterNot { it in declared }
		.sortedBy { it.name }
}

/**
 * Transforms a variant's merged manifest, failing the build when a dependency's manifest adds a
 * permission the app's own manifest does not declare. That includes the permissions the merger
 * implies for libraries with no targetSdkVersion, such as READ_PHONE_STATE.
 */
abstract class VerifyManifestPermissions : DefaultTask() {

	@get:InputFile
	@get:PathSensitive(PathSensitivity.NONE)
	abstract val mergedManifest: RegularFileProperty

	@get:InputFile
	@get:PathSensitive(PathSensitivity.RELATIVE)
	abstract val declaredManifest: RegularFileProperty

	/** The variant's application ID followed by a dot. */
	@get:Input
	abstract val ownPermissionPrefix: Property<String>

	@get:Input
	abstract val variantName: Property<String>

	/** The merger report that blames each manifest element on the manifest that added it. */
	@get:Internal
	abstract val mergerReport: RegularFileProperty

	@get:Internal
	abstract val rootDirectory: DirectoryProperty

	@get:OutputFile
	abstract val verifiedManifest: RegularFileProperty

	@TaskAction
	fun verify() {
		val mergedFile = mergedManifest.get().asFile
		val declaredFile = declaredManifest.get().asFile
		val undeclared = undeclaredPermissions(
			merged = mergedFile.inputStream().use(::readManifestPermissions),
			declared = declaredFile.inputStream().use(::readManifestPermissions),
			ownPermissionPrefix = ownPermissionPrefix.get(),
		)

		if (undeclared.isNotEmpty()) {
			val root = rootDirectory.get().asFile
			throw GradleException(
				buildString {
					appendLine("The merged ${variantName.get()} manifest requests permissions that ${declaredFile.name} does not declare:")
					undeclared.forEach { appendLine("  $it") }
					appendLine()
					appendLine("A dependency added them. ${mergerReport.get().asFile.relativeToOrSelf(root)} names which one.")
					appendLine("Declare each one the app needs in ${declaredFile.relativeToOrSelf(root)},")
					appendLine("or strip it there with tools:node=\"remove\".")
				}
			)
		}

		mergedFile.copyTo(verifiedManifest.get().asFile, overwrite = true)
	}
}

private fun File.relativeToOrSelf(base: File): File = runCatching { relativeTo(base) }.getOrDefault(this)
