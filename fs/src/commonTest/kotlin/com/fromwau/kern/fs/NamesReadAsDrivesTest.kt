package com.fromwau.kern.fs

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A name such as `c:` or `c:y`, which on Windows reads as a drive once it stands alone, stays a name in its folder.
 * Only spellings are checked, on the Windows flavour: nothing here reaches the system.
 */
class NamesReadAsDrivesTest {
    private fun windows(text: String): Path = Path(text, Flavour.Windows)

    @Test
    fun `a name that reads as a drive keeps its folder without its trailing separator`() {
        val spelled = listOf("x\\c:\\", "x\\c:/", "x\\c:y\\", "D:\\x\\c:\\", "\\\\?\\C:\\x\\c:\\").associateWith {
            windows(it).withoutTrailingSeparator().toString()
        }

        val expected = mapOf(
            "x\\c:\\" to "x\\c:",
            "x\\c:/" to "x\\c:",
            "x\\c:y\\" to "x\\c:y",
            "D:\\x\\c:\\" to "D:\\x\\c:",
            "\\\\?\\C:\\x\\c:\\" to "\\\\?\\C:\\x\\c:",
        )
        assertEquals(expected, spelled)
    }

    @Test
    fun `a root and a dot name keep their trailing separator and a name loses every one`() {
        val kept = listOf(
            "C:\\",
            "C:/",
            "\\\\server\\share\\",
            "\\\\?\\C:\\",
            "\\\\?\\UNC\\s\\h\\",
            "\\\\.\\pipe\\",
            ".\\",
            "..\\",
            "\\",
        )

        assertEquals(kept, kept.map { windows(it).withoutTrailingSeparator().toString() })
        assertEquals("C:a", windows("C:a\\").withoutTrailingSeparator().toString())
        assertEquals("a", windows("a\\\\").withoutTrailingSeparator().toString())
        assertEquals("a", windows("a\\.\\").withoutTrailingSeparator().toString())
        assertEquals("a\\b", windows("a\\b").withoutTrailingSeparator().toString())
    }

    @Test
    fun `a name that reads as a drive keeps its folder read by its names`() {
        assertEquals("D:\\x\\c:y", windows("D:\\x\\.\\c:y").byNames().toString())
        assertEquals(".\\c:y", windows("x\\..\\c:y").byNames().toString())
    }

    @Test
    fun `an entry that reads as a drive is reached in the folder it is an entry of`() {
        val level = PathLevel(windows("D:\\x"))

        assertEquals("D:\\x\\c:", level.pathOf(OsString("c:")).toString())
        assertEquals("D:\\x\\c:y", level.pathOf(OsString("c:y")).toString())
    }

    @Test
    fun `a leftover of a file whose name reads as a drive names the file in its folder`() {
        val copy = windows("D:\\x\\.c:y.0198c5a0-0000-7000-8000-000000000000.bak")

        assertEquals("D:\\x\\c:y", copy.asLeftover(via = null)?.file.toString())
    }

    @Test
    fun `a path moved with its folder keeps a name that reads as a drive below it`() {
        val moved = windows("D:\\x\\c:y").movedTo(from = windows("D:\\x"), to = windows("D:\\z"))

        assertEquals(windows("D:\\z\\c:y"), moved)
        assertEquals(listOf(OsString("c:y")), windows("D:\\x\\c:y").namesBelowOrNull(windows("D:\\x")))
    }

    @Test
    fun `a writer is given a name that reads as a drive without the dot that keeps it a name`() {
        val names = listOf(".\\c:y", ".\\c:\\x", "sub\\c:y", "a\\b", ".").associateWith {
            windows(it).writerName().toString()
        }

        val expected = mapOf(
            ".\\c:y" to "c:y",
            ".\\c:\\x" to "c:/x",
            "sub\\c:y" to "sub/c:y",
            "a\\b" to "a/b",
            "." to "",
        )
        assertEquals(expected, names)
    }

    @Test
    fun `the name a writer is given leads back to the relative path it came from`() {
        val relative = listOf(".\\c:y", ".\\c:\\x", "sub\\c:y", "a\\b").map(::windows)

        assertEquals(relative, relative.map { it.writerName().asRelativePath(Flavour.Windows) })
    }

    @Test
    fun `the pid file of an instance whose name reads as a drive is in the state folder`() {
        val root = windows("D:\\x")
        val dirs = BaseDirs(root, root, root, root, root, root).forApp("app").assertSuccess()

        assertEquals("D:\\x\\app\\c:y.pid", dirs.pidFileOf("c:y").toString())
    }
}
