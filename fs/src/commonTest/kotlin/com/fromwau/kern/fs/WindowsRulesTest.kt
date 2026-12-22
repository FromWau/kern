package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class WindowsRulesTest {
    private fun bytes(vararg units: Int): ByteArray = ByteArray(units.size) { units[it].toByte() }

    private fun named(
        flavour: Flavour,
        vararg units: Int,
    ): Path = Path("a", flavour) / OsString.fromSystemBytes(bytes(*units))

    @Test
    fun `a Windows path holding a byte outside UTF-8 is InvalidName as it would reach another file`() {
        val path = named(Flavour.Windows, 0x63, 0x61, 0x66, 0xE9)

        assertEquals(Err(FileError.InvalidName(path, NameProblem.NotWtf8)), path.refusedName())
    }

    @Test
    fun `a Windows path holding a pair as two halves is InvalidName as it would reach another file`() {
        val path = named(Flavour.Windows, 0xED, 0xA0, 0x80, 0xED, 0xB0, 0x80)

        assertEquals(Err(FileError.InvalidName(path, NameProblem.NotWtf8)), path.refusedName())
    }

    @Test
    fun `ERROR_INVALID_NAME on a name with a trailing separator is NotFound and on any other name Other`() {
        assertEquals(SystemCause.NotFound, windowsCause(123u, Path("C:\\a\\file.txt\\", Flavour.Windows)))
        assertEquals(SystemCause.Other, windowsCause(123u, Path("C:\\a\\file.txt", Flavour.Windows)))
    }

    @Test
    fun `a Windows path holding a lone surrogate is handed on`() {
        assertNull(Path("a\\b" + Char(0xD800), Flavour.Windows).refusedName())
    }

    @Test
    fun `a POSIX path holding a byte outside UTF-8 is handed on`() {
        assertNull(named(Flavour.Posix, 0x63, 0x61, 0x66, 0xE9).refusedName())
    }

    @Test
    fun `FILETIME ticks name the instant they count from 1601 in hundreds of nanoseconds`() {
        assertEquals(Instant.parse("1601-01-01T00:00:00Z"), instantOfWindowsTicks(0L))
        assertEquals(Instant.parse("1970-01-01T00:00:00Z"), instantOfWindowsTicks(116_444_736_000_000_000L))
        assertEquals(Instant.parse("1970-01-01T00:00:00.0000001Z"), instantOfWindowsTicks(116_444_736_000_000_001L))
        assertEquals(WINDOWS_NO_TIME, instantOfWindowsTicks(0L))
    }

    @Test
    fun `an instant is the FILETIME ticks that name it back`() {
        for (ticks in listOf(1L, 116_444_736_000_000_000L, 133_000_000_000_000_123L)) {
            assertEquals(ticks, windowsTicksOf(instantOfWindowsTicks(ticks)))
        }
    }

    @Test
    fun `an instant below a tick is cut to the tick before it`() {
        assertEquals(116_444_736_000_000_000L, windowsTicksOf(Instant.parse("1970-01-01T00:00:00.000000099Z")))
    }

    @Test
    fun `FILETIME zero and all ones and what lies outside the ticks have no ticks`() {
        // Zero means leave the time alone, and all ones stop updating it through this handle.
        assertNull(windowsTicksOf(Instant.parse("1601-01-01T00:00:00Z")))
        assertNull(windowsTicksOf(Instant.parse("1601-01-01T00:00:00.000000099Z")))
        assertNull(windowsTicksOf(Instant.parse("1600-12-31T23:59:59.9999999Z")))
        assertNull(windowsTicksOf(Instant.parse("+40000-01-01T00:00:00Z")))
    }

    @Test
    fun `a full path goes behind the verbatim prefix and a UNC path behind its UNC form`() {
        assertEquals("\\\\?\\C:\\a\\b", verbatimOf("C:\\a\\b"))
        assertEquals("\\\\?\\UNC\\server\\share\\a", verbatimOf("\\\\server\\share\\a"))
    }

    @Test
    fun `a verbatim path and a device path keep their own prefix`() {
        assertEquals("\\\\?\\C:\\a.", verbatimOf("\\\\?\\C:\\a."))
        assertEquals("\\\\.\\COM3", verbatimOf("\\\\.\\COM3"))
    }

    @Test
    fun `a path goes to Windows with a backslash for each slash`() {
        assertEquals("C:\\a\\b", Path("C:/a\\b", Flavour.Windows).windowsSpelling())
        assertEquals("\\\\server\\share\\a", Path("//server/share/a", Flavour.Windows).windowsSpelling())
        assertEquals("..\\sub\\b.txt", Path("../sub/b.txt", Flavour.Windows).windowsSpelling())
    }

    @Test
    fun `a verbatim path goes to Windows unit for unit with its slashes kept`() {
        assertEquals("\\\\?\\C:\\a/b", Path("\\\\?\\C:\\a/b", Flavour.Windows).windowsSpelling())
        assertEquals("\\\\?\\UNC\\s\\sh\\a/b", Path("\\\\?\\UNC\\s\\sh\\a/b", Flavour.Windows).windowsSpelling())
        assertEquals("\\\\?\\Volume/x\\a/b", Path("\\\\?\\Volume/x\\a/b", Flavour.Windows).windowsSpelling())
    }

    @Test
    fun `only a prefix written with backslashes makes a path verbatim`() {
        assertEquals("\\\\?\\C:\\a", Path("//?/C:/a", Flavour.Windows).windowsSpelling())
        assertEquals("\\\\?\\C:\\a", Path("\\\\?/C:/a", Flavour.Windows).windowsSpelling())
    }

    @Test
    fun `an absolute link target of 260 units or more is stored behind the verbatim prefix`() {
        val long = "d".repeat(257)
        assertEquals("\\\\?\\C:\\$long", storedLinkTarget(Path("C:/$long", Flavour.Windows), onDriveC))
        assertEquals(
            "\\\\?\\UNC\\server\\share\\$long",
            storedLinkTarget(Path("\\\\server\\share\\$long", Flavour.Windows), onDriveC),
        )
    }

    @Test
    fun `a long absolute link target loses its dots before it goes behind the verbatim prefix`() {
        val long = "d".repeat(257)
        assertEquals("\\\\?\\C:\\$long", storedLinkTarget(Path("C:\\x\\..\\.\\$long", Flavour.Windows), onDriveC))
    }

    @Test
    fun `a long link target rooted on no drive is stored behind the verbatim prefix on the drive of the link`() {
        val long = "d".repeat(300)
        assertEquals("\\\\?\\C:\\$long", storedLinkTarget(Path("/$long", Flavour.Windows), onDriveC))
        assertEquals(
            "\\\\?\\UNC\\server\\share\\$long",
            storedLinkTarget(Path("\\x\\..\\$long", Flavour.Windows)) { "\\\\server\\share\\links\\link" },
        )
    }

    @Test
    fun `a rooted link target of 260 units only with its drive goes behind the verbatim prefix`() {
        for (units in 257..258) {
            val long = "d".repeat(units)
            assertEquals("\\\\?\\C:\\$long", storedLinkTarget(Path("/$long", Flavour.Windows), onDriveC))
        }
    }

    @Test
    fun `a rooted link target under 260 units with its drive is stored as written`() {
        val short = "d".repeat(256)
        assertEquals("\\$short", storedLinkTarget(Path("/$short", Flavour.Windows), onDriveC))
    }

    @Test
    fun `a long rooted link target whose link cannot be made absolute is stored as written`() {
        val long = "d".repeat(300)
        assertEquals("\\$long", storedLinkTarget(Path("/$long", Flavour.Windows)) { null })
    }

    @Test
    fun `a short or relative or verbatim link target is stored with a backslash for each slash only`() {
        val short = "d".repeat(256)
        assertEquals("C:\\$short", storedLinkTarget(Path("C:/$short", Flavour.Windows), onDriveC))
        val long = "d".repeat(300)
        assertEquals("..\\$long", storedLinkTarget(Path("../$long", Flavour.Windows), onDriveC))
        assertEquals("\\\\?\\C:\\a/$long", storedLinkTarget(Path("\\\\?\\C:\\a/$long", Flavour.Windows), onDriveC))
    }

    @Test
    fun `attributes read as the C runtime reads them as a mode`() {
        val readOnly = WindowsAttribute.READONLY.bit
        val folder = WindowsAttribute.DIRECTORY.bit

        assertEquals(0b110_110_110, modeOfWindowsAttributes(0u, "a.txt"))
        assertEquals(0b100_100_100, modeOfWindowsAttributes(readOnly, "a.txt"))
        assertEquals(0b111_111_111, modeOfWindowsAttributes(folder, "dir"))
        assertEquals(0b101_101_101, modeOfWindowsAttributes(readOnly or folder, "dir"))
        assertEquals(0b111_111_111, modeOfWindowsAttributes(0u, "run.EXE"))
        assertEquals(0b111_111_111, modeOfWindowsAttributes(0u, "run.cmd"))
        assertEquals(0b110_110_110, modeOfWindowsAttributes(0u, "exe"))
    }

    @Test
    fun `only the owner write bit of a mode decides the read-only flag`() {
        val readOnly = WindowsAttribute.READONLY.bit
        val folder = WindowsAttribute.DIRECTORY.bit

        assertEquals(folder, windowsAttributesFor(folder or readOnly, 0b010_000_000))
        assertEquals(folder or readOnly, windowsAttributesFor(folder, 0b100_111_111))
        assertEquals(readOnly, windowsAttributesFor(readOnly, 0))
    }

    @Test
    fun `a reparse point is a Symlink only for its own type and when it stands for another entry`() {
        val reparsePoint = WindowsAttribute.REPARSE_POINT.bit
        val link = reparsePoint or WindowsAttribute.DIRECTORY.bit

        assertEquals(FileType.Symlink, typeOfWindowsAttributes(link, ownType = true) { true })
        assertEquals(FileType.Directory, typeOfWindowsAttributes(link, ownType = true) { false })
        assertEquals(FileType.Directory, typeOfWindowsAttributes(link, ownType = false) { error("asked") })
        assertEquals(FileType.Regular, typeOfWindowsAttributes(reparsePoint, ownType = false) { true })
        assertEquals(FileType.Regular, typeOfWindowsAttributes(0u, ownType = true) { error("asked") })
    }

    @Test
    fun `an NT path reads as the verbatim path of the first drive whose device holds it`() {
        val drives = mapOf('C' to "\\Device\\HarddiskVolume3", 'R' to "\\Device\\Ramdisk0", 'S' to "\\Device\\Ramdisk0")

        assertEquals("\\\\?\\R:\\x\\y", verbatimDrivePathOf("\\Device\\Ramdisk0\\x\\y", drives))
        assertEquals("\\\\?\\C:\\", verbatimDrivePathOf("\\Device\\HarddiskVolume3\\", drives))
    }

    @Test
    fun `an NT path on the device of no drive has no drive path`() {
        val drives = mapOf('C' to "\\Device\\HarddiskVolume3")

        assertNull(verbatimDrivePathOf("\\Device\\HarddiskVolume30\\x", drives))
        assertNull(verbatimDrivePathOf("\\Device\\Ramdisk0\\x", drives))
    }

    @Test
    fun `a file owned by the default owner of the token is owned by this process as an elevated admin makes it`() {
        assertTrue(ownedByToken("Administrators", user = "runner", defaultOwner = "Administrators") { a, b -> a == b })
    }

    @Test
    fun `a file owned by the user of the token is owned by this process`() {
        assertTrue(ownedByToken("runner", user = "runner", defaultOwner = "Administrators") { a, b -> a == b })
    }

    @Test
    fun `a file owned by neither the user nor the default owner of the token is not owned by this process`() {
        assertFalse(ownedByToken("other", user = "runner", defaultOwner = "Administrators") { a, b -> a == b })
    }

    @Test
    fun `a real path is below another whichever of them is verbatim`() {
        val forms = listOf(
            listOf("C:\\x", "\\\\?\\C:\\x"),
            listOf("\\\\server\\share", "\\\\?\\UNC\\server\\share"),
        )
        for (folders in forms) for (folder in folders) for (other in folders) {
            val above = Path(folder, Flavour.Windows)

            assertTrue(Path("$other\\a.\\b", Flavour.Windows).isAtOrBelow(above), "$other below $folder")
            assertTrue(Path(other, Flavour.Windows).isAtOrBelow(above), "$other at $folder")
            assertEquals(above.inOneForm(), Path(other, Flavour.Windows).inOneForm())
        }
        val drive = Path("\\\\?\\C:\\x", Flavour.Windows)
        assertFalse(Path("C:\\xy", Flavour.Windows).isAtOrBelow(drive))
        assertFalse(Path("\\\\C:\\x", Flavour.Windows).isAtOrBelow(drive))
    }

    @Test
    fun `a place in a walk of a verbatim root is named behind the prefix and any other as it is`() {
        val verbatim = Path("\\\\?\\C:\\x", Flavour.Windows)
        val plain = Path("C:\\x\\a.", Flavour.Windows)
        val named = Path("\\\\?\\C:\\x\\a.", Flavour.Windows)
        assertEquals(named, plain.namedAs(verbatim))
        assertEquals(named, named.namedAs(verbatim))
        assertEquals(plain, plain.namedAs(Path("C:\\x", Flavour.Windows)))

        val share = Path("\\\\server\\share\\a.", Flavour.Windows)
        val root = Path("\\\\?\\UNC\\server\\share", Flavour.Windows)
        assertEquals(Path("\\\\?\\UNC\\server\\share\\a.", Flavour.Windows), share.namedAs(root))
        assertEquals(Path("/x/a."), Path("/x/a.").namedAs(Path("/x")))
    }

    @Test
    fun `a path of a volume without a letter and a path of another system keep their form`() {
        for (volume in listOf("\\\\?\\Volume{01234567}\\x", "\\\\.\\COM3", "C:\\x")) {
            assertEquals(Path(volume, Flavour.Windows), Path(volume, Flavour.Windows).inOneForm())
        }
        val posix = Path("\\\\?\\C:\\x", Flavour.Posix)
        assertEquals(posix, posix.inOneForm())
    }
}

/** Where a link on drive C is, as `GetFullPathNameW` names it. */
private val onDriveC = { "C:\\links\\link" }
