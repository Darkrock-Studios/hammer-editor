package fileio

import com.darkrockstudios.apps.hammer.common.fileio.okio.writeAtomically
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
		ffs.delete(dir / ".entry.toml.tmp")
	}
}
