package com.darkrockstudios.build

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ManifestPermissionsTest {

	private fun manifest(body: String) = """
		<?xml version="1.0" encoding="utf-8"?>
		<manifest xmlns:android="http://schemas.android.com/apk/res/android"
			xmlns:tools="http://schemas.android.com/tools">
			$body
			<application/>
		</manifest>
	""".trimIndent().byteInputStream()

	private val declared = readManifestPermissions(
		manifest(
			"""
			<uses-permission android:name="android.permission.INTERNET"/>
			<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="29"/>
			<uses-permission android:name="android.permission.READ_PHONE_STATE" tools:node="remove"/>
			"""
		)
	)

	@Test
	fun `Merged manifest matching the declared permissions passes`() {
		val merged = readManifestPermissions(
			manifest(
				"""
				<uses-permission android:name="android.permission.INTERNET"/>
				<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="29"/>
				"""
			)
		)

		val undeclared = undeclaredPermissions(merged, declared, "com.example.app.")

		assertTrue(undeclared.isEmpty())
	}

	@Test
	fun `Permission a dependency added is reported`() {
		val merged = readManifestPermissions(
			manifest(
				"""
				<uses-permission android:name="android.permission.INTERNET"/>
				<uses-permission android:name="android.permission.READ_PHONE_STATE"/>
				<uses-permission-sdk-23 android:name="android.permission.CAMERA"/>
				"""
			)
		)

		val undeclared = undeclaredPermissions(merged, declared, "com.example.app.")

		assertEquals(
			listOf("android.permission.CAMERA", "android.permission.READ_PHONE_STATE"),
			undeclared.map { it.name },
		)
	}

	@Test
	fun `Permission that lost its maxSdkVersion is reported`() {
		val merged = readManifestPermissions(
			manifest("""<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE"/>""")
		)

		val undeclared = undeclaredPermissions(merged, declared, "com.example.app.")

		assertEquals(listOf(ManifestPermission("uses-permission", "android.permission.WRITE_EXTERNAL_STORAGE", null)), undeclared)
	}

	@Test
	fun `App's own permissions are allowed`() {
		val merged = readManifestPermissions(
			manifest(
				"""<uses-permission android:name="com.example.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"/>"""
			)
		)

		val undeclared = undeclaredPermissions(merged, declared, "com.example.app.")

		assertTrue(undeclared.isEmpty())
	}
}
