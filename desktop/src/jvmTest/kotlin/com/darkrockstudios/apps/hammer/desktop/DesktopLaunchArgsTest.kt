package com.darkrockstudios.apps.hammer.desktop

import com.darkrockstudios.apps.hammer.common.components.projectroot.ProjectDeepLink
import com.github.ajalt.clikt.core.CliktError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class DesktopLaunchArgsTest {

	@Test
	fun `launch help points at the command line interface`() {
		val help = launchHelp()
		assertTrue("hammer help" in help)
	}

	@Test
	fun `empty args yield defaults`() {
		val args = parseDesktopLaunchArgs(emptyArray())
		assertEquals(false, args.devMode)
		assertNull(args.projectName)
		assertNull(args.deepLink)
		assertEquals(false, args.noPlugins)
	}

	@Test
	fun `dev flag sets devMode`() {
		val args = parseDesktopLaunchArgs(arrayOf("--dev"))
		assertEquals(true, args.devMode)
	}

	@Test
	fun `no-plugins flag turns runtime plugins off for the run`() {
		val args = parseDesktopLaunchArgs(arrayOf("--no-plugins"))
		assertEquals(true, args.noPlugins)
	}

	@Test
	fun `project name is captured`() {
		val args = parseDesktopLaunchArgs(arrayOf("--project", "My Novel"))
		assertEquals("My Novel", args.projectName)
		assertNull(args.deepLink)
	}

	@Test
	fun `scene target maps to ProjectDeepLink Scene`() {
		val args = parseDesktopLaunchArgs(arrayOf("--project", "Novel", "--scene", "42"))
		assertEquals(ProjectDeepLink.Scene(42), args.deepLink)
	}

	@Test
	fun `note target maps to ProjectDeepLink Note`() {
		val args = parseDesktopLaunchArgs(arrayOf("--project", "Novel", "--note", "7"))
		assertEquals(ProjectDeepLink.Note(7), args.deepLink)
	}

	@Test
	fun `entry target maps to ProjectDeepLink EncyclopediaEntry`() {
		val args = parseDesktopLaunchArgs(arrayOf("--project", "Novel", "--entry", "13"))
		assertEquals(ProjectDeepLink.EncyclopediaEntry(13), args.deepLink)
	}

	@Test
	fun `timeline-event target maps to ProjectDeepLink TimelineEvent`() {
		val args = parseDesktopLaunchArgs(arrayOf("--project", "Novel", "--timeline-event", "99"))
		assertEquals(ProjectDeepLink.TimelineEvent(99), args.deepLink)
	}

	@Test
	fun `multiple targets are rejected`() {
		assertThrows<CliktError> {
			parseDesktopLaunchArgs(arrayOf("--project", "Novel", "--scene", "1", "--note", "2"))
		}
	}

	@Test
	fun `an unknown argument is described`() {
		val error = assertThrows<CliktError> { parseDesktopLaunchArgs(arrayOf("--bogus")) }
		assertTrue("--bogus" in describeLaunchArgsError(error))
	}

	@Test
	fun `target without project is rejected`() {
		assertThrows<CliktError> {
			parseDesktopLaunchArgs(arrayOf("--scene", "1"))
		}
	}

	@Test
	fun `a handed-over launch parses without exiting`() {
		assertEquals(ProjectDeepLink.Note(7), parseHandedOffLaunchArgs(listOf("--project", "Novel", "--note", "7"))?.deepLink)
		assertNull(parseHandedOffLaunchArgs(listOf("--help")))
		assertNull(parseHandedOffLaunchArgs(listOf("--scene", "3")))
	}
}
