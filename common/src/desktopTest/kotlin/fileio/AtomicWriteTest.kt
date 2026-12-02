package fileio

import com.darkrockstudios.apps.hammer.common.data.encyclopediarepository.EncyclopediaDatasource
import com.darkrockstudios.apps.hammer.common.fileio.okio.isLeftoverAtomicWrite
import com.darkrockstudios.apps.hammer.common.fileio.okio.writeAtomically
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Sink
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AtomicWriteTest {

	private lateinit var ffs: FakeFileSystem
	private val dir = "/data".toPath()
	private val file = dir / "entry.toml"

	@BeforeEach
	fun setup() {
		ffs = FakeFileSystem()
		ffs.createDirectories(dir)
	}

	@AfterEach
	fun tearDown() {
		ffs.checkNoOpenFiles()
	}

	@Test
	fun `writes a new file and leaves nothing else beside it`() {
		ffs.writeAtomically(file) { writeUtf8("hello") }

		assertEquals("hello", ffs.read(file) { readUtf8() })
		assertEquals(listOf(file), ffs.list(dir))
	}

	@Test
	fun `replaces an existing file`() {
		ffs.write(file) { writeUtf8("old") }

		ffs.writeAtomically(file) { writeUtf8("new") }

		assertEquals("new", ffs.read(file) { readUtf8() })
		assertEquals(listOf(file), ffs.list(dir))
	}

	@Test
	fun `a failed write keeps the old content and cleans up`() {
		ffs.write(file) { writeUtf8("old") }

		assertFailsWith<IOException> {
			ffs.writeAtomically(file) {
				writeUtf8("half")
				throw IOException("disk full")
			}
		}

		assertEquals("old", ffs.read(file) { readUtf8() })
		assertEquals(listOf(file), ffs.list(dir))
	}

	@Test
	fun `a temp file that can't be removed after a failed write doesn't hide the write's error`() {
		ffs.write(file) { writeUtf8("old") }
		val undeletable = object : ForwardingFileSystem(ffs) {
			override fun delete(path: Path, mustExist: Boolean) = throw IOException("locked")
		}

		val error = assertFailsWith<IOException> {
			undeletable.writeAtomically(file) {
				writeUtf8("half")
				throw IOException("disk full")
			}
		}

		assertEquals("disk full", error.message)
		assertEquals("old", ffs.read(file) { readUtf8() })
		ffs.list(dir).filter { it != file }.forEach { ffs.delete(it) }
	}

	@Test
	fun `overlapping writes of one file don't share a temp file`() {
		ffs.writeAtomically(file) {
			writeUtf8("outer")
			ffs.writeAtomically(file) { writeUtf8("inner") }
		}

		assertEquals("outer", ffs.read(file) { readUtf8() })
		assertEquals(listOf(file), ffs.list(dir))
	}

	@Test
	fun `the temp file is short, hidden and never an entry filename`() {
		val tempNames = mutableListOf<String>()
		val recording = object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink {
				tempNames += file.name
				return super.sink(file, mustCreate)
			}
		}
		val longName = dir / "person~5~${"n".repeat(240)}.toml"

		recording.writeAtomically(longName) { writeUtf8("hello") }

		val temp = tempNames.single()
		assertTrue(temp.startsWith("."))
		assertTrue(temp.length <= 32)
		assertFalse(EncyclopediaDatasource.isEntryFilename(temp))
	}

	@Test
	fun `moving from another file leaves only the target, with the new content`() {
		val old = dir / "old.toml"
		ffs.write(old) { writeUtf8("old") }

		ffs.writeAtomically(file, movingFrom = old) { writeUtf8("new") }

		assertEquals("new", ffs.read(file) { readUtf8() })
		assertEquals(listOf(file), ffs.list(dir))
	}

	@Test
	fun `a failed write while moving leaves the source where it was`() {
		val old = dir / "old.toml"
		ffs.write(old) { writeUtf8("old") }

		assertFailsWith<IOException> {
			ffs.writeAtomically(file, movingFrom = old) {
				writeUtf8("half")
				throw IOException("disk full")
			}
		}

		assertEquals("old", ffs.read(old) { readUtf8() })
		assertEquals(listOf(old), ffs.list(dir))
	}

	@Test
	fun `a failed replace while moving puts the source back`() {
		val old = dir / "old.toml"
		ffs.write(old) { writeUtf8("old") }
		val failsOnTempMove = object : ForwardingFileSystem(ffs) {
			override fun atomicMove(source: Path, target: Path) {
				if (source.name.endsWith(".tmp")) throw IOException("rename refused")
				super.atomicMove(source, target)
			}
		}

		assertFailsWith<IOException> {
			failsOnTempMove.writeAtomically(file, movingFrom = old) { writeUtf8("new") }
		}

		assertEquals("old", ffs.read(old) { readUtf8() })
		assertEquals(listOf(old), ffs.list(dir))
	}

	@Test
	fun `every temp file it writes is recognized as a leftover`() {
		val temps = mutableListOf<Path>()
		val recording = object : ForwardingFileSystem(ffs) {
			override fun sink(file: Path, mustCreate: Boolean): Sink {
				if (file != this@AtomicWriteTest.file) temps += file
				return super.sink(file, mustCreate)
			}
		}

		repeat(500) { recording.writeAtomically(file) { writeUtf8("x") } }

		assertEquals(500, temps.size)
		assertTrue(temps.all { isLeftoverAtomicWrite(it) })
		assertFalse(isLeftoverAtomicWrite(file))
	}

	@Test
	fun `a commit that does not replace keeps the old content and cleans up`() {
		ffs.write(file) { writeUtf8("old") }

		ffs.writeAtomically(file, commit = { }) { writeUtf8("new") }

		assertEquals("old", ffs.read(file) { readUtf8() })
		assertEquals(listOf(file), ffs.list(dir))
	}

	@Test
	fun `a commit that replaces writes the new content`() {
		ffs.write(file) { writeUtf8("old") }
		var tempSeenBeforeReplace = false

		ffs.writeAtomically(file, commit = { replace ->
			tempSeenBeforeReplace = ffs.list(dir).size == 2
			replace()
		}) { writeUtf8("new") }

		assertTrue(tempSeenBeforeReplace)
		assertEquals("new", ffs.read(file) { readUtf8() })
		assertEquals(listOf(file), ffs.list(dir))
	}
}
