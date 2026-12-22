package com.fromwau.kern.path

import com.fromwau.kern.path.Component.CurrentDir
import com.fromwau.kern.path.Component.Prefix
import com.fromwau.kern.path.Component.Root
import com.fromwau.kern.path.WindowsPrefix.DeviceNs
import com.fromwau.kern.path.WindowsPrefix.Disk
import com.fromwau.kern.path.WindowsPrefix.Unc
import com.fromwau.kern.path.WindowsPrefix.Verbatim
import com.fromwau.kern.path.WindowsPrefix.VerbatimDisk
import com.fromwau.kern.path.WindowsPrefix.VerbatimUnc
import kotlin.math.sign
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class WindowsPathRulesTest {
    @Test
    fun `components and roots follow Rust on the Windows flavour`() {
        for (row in windowsQueries) {
            val path = windows(row.text)

            assertEquals(row.components, path.components(), row.text)
            assertEquals(
                listOf(row.absolute, row.root, row.trailing),
                listOf(path.isAbsolute, path.hasRoot, path.hasTrailingSeparator),
                row.text,
            )
            assertEquals(row.text, path.toString(), row.text)
        }
    }

    @Test
    fun `names parents stems and extensions follow Rust on the Windows flavour`() {
        for (row in windowsQueries) {
            val path = windows(row.text)

            assertEquals(
                listOf(row.name, row.parent, row.stem, row.extension),
                listOf(path.nameOrNull(), path.parentOrNull(), path.stemOrNull(), path.extensionOrNull())
                    .map { it?.toString() },
                row.text,
            )
            assertEquals(row.ancestors, path.ancestors().map { it.toString() }.toList(), row.text)
        }
    }

    @Test
    fun `a Windows path starts in the working directory unless a root or a prefix leads it`() {
        val inWorkingDirectory = listOf("", "a", ".", "..\\a", "a\\b", "1:a")
        val elsewhere = listOf(
            "\\a",
            "/a",
            "C:",
            "c:a",
            "C:\\a",
            "\\\\server\\share",
            "//server/share",
            "\\\\?\\x",
            "\\\\.\\COM1",
        )

        assertEquals(inWorkingDirectory, inWorkingDirectory.filter { windows(it).startsInWorkingDirectory })
        assertEquals(emptyList(), elsewhere.filter { windows(it).startsInWorkingDirectory })
    }

    @Test
    fun `a drive alone has no name and no parent`() {
        val drive = windows("C:")

        assertNull(drive.nameOrNull())
        assertNull(drive.parentOrNull())
        assertEquals(listOf("C:"), drive.ancestors().map { it.toString() }.toList())
    }

    @Test
    fun `a parent keeps the prefix and the root of a Windows path`() {
        val texts = listOf("C:a", "\\a", "\\\\server\\share\\x", "C:./a", "\\\\?\\C:\\x\\.\\y")

        assertEquals(
            listOf("C:", "\\", "\\\\server\\share\\", "C:.", "\\\\?\\C:\\x\\."),
            texts.map { windows(it).parentOrNull()?.toString() },
        )
        assertEquals(Flavour.Windows, windows("C:a").parentOrNull()?.flavour)
    }

    @Test
    fun `a share or a device alone has no parent`() {
        assertNull(windows("\\\\server\\share").parentOrNull())
        assertNull(windows("\\\\.\\COM3").parentOrNull())
    }

    @Test
    fun `absolute needs a prefix and a root on Windows`() {
        val paths = listOf("\\a", "/", "C:a", "C:\\a", "\\\\server\\share\\x").map(::windows)

        assertEquals(listOf(false, false, false, true, true), paths.map { it.isAbsolute })
        assertEquals(listOf(true, true, false), paths.take(3).map { it.hasRoot })
    }

    @Test
    fun `each Windows prefix parses as Rust does`() {
        val server = OsString("server")
        val share = OsString("share")

        assertEquals(listOf(Prefix(Disk('C')), Root, normal("X")), windows("c:\\X").components())
        assertEquals(listOf(Prefix(Unc(server, share)), Root), windows("\\\\server\\share").components())
        assertEquals(listOf(Prefix(VerbatimDisk('C')), Root, normal("x")), windows("\\\\?\\C:\\x").components())
        assertEquals(listOf(Prefix(Verbatim(OsString("C:/x")))), windows("\\\\?\\C:/x").components())
        assertEquals(
            listOf(Prefix(VerbatimUnc(server, share)), Root, normal("x")),
            windows("\\\\?\\UNC\\server\\share\\x").components(),
        )
        assertEquals(listOf(Prefix(DeviceNs(OsString("COM3"))), Root), windows("\\\\.\\COM3").components())
        assertEquals(listOf(Root, normal("server")), windows("\\\\server").components())
        assertEquals(
            listOf(Prefix(VerbatimDisk('C')), Root, normal("x"), CurrentDir, normal("y")),
            windows("\\\\?\\C:\\x\\.\\y").components(),
        )
        assertEquals(listOf(Prefix(Unc(OsString("?"), OsString("x"))), Root), windows("\\\\?/x").components())
        assertEquals(listOf(Prefix(Unc(server, share)), Root, normal("x")), windows("//server/share/x").components())
        assertFalse(windows("\\\\?\\C:\\x/").hasTrailingSeparator)
    }

    @Test
    fun `equality and order follow Rust on the Windows flavour`() {
        for (row in windowsPairs) {
            val left = windows(row.left)
            val right = windows(row.right)

            assertEquals(
                listOf(row.equal, row.order),
                listOf(left == right, left.compareTo(right).sign),
                row.toString(),
            )
        }
    }

    @Test
    fun `prefixes suffixes and rests follow Rust on the Windows flavour`() {
        for (row in windowsStrips) {
            val path = windows(row.path)
            val base = windows(row.base)

            assertEquals(
                listOf(row.rest, row.startsWith),
                listOf(path.relativeToOrNull(base)?.toString(), path.startsWith(base)),
                row.toString(),
            )
        }
        for (row in windowsEnds) {
            assertEquals(row.endsWith, windows(row.path).endsWith(windows(row.child)), row.toString())
        }
    }

    @Test
    fun `lexical normalisation follows Rust on the Windows flavour`() {
        for (row in windowsQueries) {
            assertEquals(row.normalized, windows(row.text).normalizedOrNull()?.toString(), row.text)
        }
    }

    @Test
    fun `Windows equality takes both separators and any case of drive letter only`() {
        assertEquals(windows("a/b"), windows("a\\b"))
        assertEquals(windows("C:\\x"), windows("c:/x"))
        assertNotEquals(windows("C:\\x"), windows("C:\\X"))
        assertNotEquals(windows("C:\\x"), windows("\\\\?\\C:\\x"))
    }

    @Test
    fun `a name that is also a drive stays a name when normalised`() =
        assertEquals("\\c:\\x", windows("/c:/x").normalizedOrNull()?.toString())

    @Test
    fun `an entry whose name reads as a drive stays in its folder where a join lets it replace the folder`() {
        val folders = listOf("x", "D:\\x\\", "\\\\?\\C:\\x", "C:", "\\", "")

        val entries = folders.map { windows(it).entry(OsString("c:y")) }
        assertEquals(
            listOf("x\\c:y", "D:\\x\\c:y", "\\\\?\\C:\\x\\c:y", "C:c:y", "\\c:y", ".\\c:y"),
            entries.map { it.toString() },
        )
        assertEquals(List(folders.size) { OsString("c:y") }, entries.map { it.nameOrNull() })
        assertEquals("x\\y", windows("x").entry(OsString("y")).toString())
        assertEquals("c:y", (windows("x") / "c:y").toString())
    }

    @Test
    fun `an entry of a verbatim folder is one name whatever separators other than its own it holds`() {
        val folders = listOf(
            "\\\\?\\C:\\x",
            "\\\\?\\C:\\x\\",
            "\\\\?\\C:\\x/",
            "\\\\?\\C:",
            "\\\\?\\UNC\\s\\h\\x",
        )
        val names = listOf("a/..", "a/b", "../a", "./a", "a/", "...").map(::OsString)

        for (folder in folders) assertEquals(names, names.map { windows(folder).entry(it).nameOrNull() }, folder)
        assertEquals("\\\\?\\C:\\x\\a/..", windows("\\\\?\\C:\\x").entry(OsString("a/..")).toString())
    }

    @Test
    fun `an empty name and the dot names are joined to a verbatim folder`() = assertEquals(
        listOf("\\\\?\\C:\\x\\", "\\\\?\\C:\\x", "\\\\?\\C:\\"),
        listOf("", ".", "..").map { windows("\\\\?\\C:\\x").entry(OsString(it)).toString() },
    )

    @Test
    fun `a rest that starts at a root is no network path and joins back to the path`() {
        val rests = mapOf(
            "C:\\\\s\\h\\f" to "\\s\\h\\f",
            "C:\\\\\\s\\h\\f" to "\\s\\h\\f",
            "C://s/h/f" to "/s/h/f",
            "C:\\\\.\\COM3" to "\\.\\COM3",
            "C:\\\\?\\x" to "\\?\\x",
            "C:\\\\" to "\\",
        )

        for ((val text = key, val rest = value) in rests) {
            val below = windows(text).relativeToOrNull(windows("C:"))

            assertEquals(rest, below?.toString(), text)
            assertEquals(windows(text), windows("C:") / checkNotNull(below), text)
        }
        assertEquals("\\s\\h", windows("\\\\?\\C:\\\\s\\h").relativeToOrNull(windows("\\\\?\\C:")).toString())
        assertEquals("\\\\s\\h\\f", windows("\\\\s\\h\\f").relativeToOrNull(windows("")).toString())
    }

    @Test
    fun `a rest or a normalised path that starts with a name read as a drive keeps it a name`() {
        assertEquals(".\\c:y", windows("x\\c:y").relativeToOrNull(windows("x")).toString())
        assertEquals(".\\c:\\z", windows("C:c:\\z").relativeToOrNull(windows("C:")).toString())
        assertEquals(".\\c:y", windows("x\\..\\c:y").normalizedOrNull().toString())
        assertEquals("\\x", windows("C:\\x").relativeToOrNull(windows("C:")).toString())
    }

    @Test
    fun `a verbatim name ending in a slash keeps its separator when normalised`() {
        val normalized = windows("\\\\?\\C:\\a/\\b").normalizedOrNull()

        assertEquals("\\\\?\\C:\\a/\\b", normalized.toString())
        assertEquals(listOf(normal("a/"), normal("b")), normalized?.components()?.drop(2))
    }

    @Test
    fun `a verbatim name is never split again when normalised`() =
        assertEquals("\\\\?\\C:\\a/..\\b", windows("\\\\?\\C:\\a/..\\b").normalizedOrNull()?.toString())

    @Test
    fun `a rest drops trailing separators and inner dots on Windows`() {
        assertEquals("b", windows("a/b/").relativeToOrNull(windows("a")).toString())
        assertEquals("b", windows("a/./b").relativeToOrNull(windows("a")).toString())
    }

    @Test
    fun `joins and derived paths follow Rust on the Windows flavour`() {
        for (row in windowsJoins) {
            assertEquals(OsString(row.result), (windows(row.base) / row.child).toOsString(), "$row")
        }
        for (row in windowsWithNames) {
            assertEquals(OsString(row.result), windows(row.base).withName(row.child).toOsString(), "$row")
        }
        for (row in windowsWithExtensions) {
            assertEquals(OsString(row.result), windows(row.base).withExtension(row.child).toOsString(), "$row")
        }
    }

    @Test
    fun `a parent joined with the name is the path again on the Windows flavour`() {
        for (row in windowsQueries) {
            val path = windows(row.text)
            val parent = path.parentOrNull() ?: continue
            val name = path.nameOrNull() ?: continue

            assertEquals(path, parent / name, row.text)
        }
    }

    @Test
    fun `a Windows join keeps the drive for a rooted child and takes a new prefix`() {
        val joins = listOf(
            Join("C:\\x", "\\y"),
            Join("C:\\x", "D:y"),
            Join("C:\\x", "D:\\y"),
            Join("C:", "y"),
            Join("C:\\x", "y"),
        )

        assertEquals(
            listOf("C:\\y", "D:y", "D:\\y", "C:y", "C:\\x\\y").map(::OsString),
            joins.map { (val base, val child) -> (windows(base) / child).toOsString() },
        )
    }

    @Test
    fun `a child of a verbatim path is joined component by component`() = assertEquals(
        listOf("\\\\?\\C:\\x\\a\\b", "\\\\?\\C:\\", "\\\\?\\C:\\x").map(::OsString),
        listOf("a/b", "..", ".").map { (windows("\\\\?\\C:\\x") / it).toOsString() },
    )

    @Test
    fun `a child of the other flavour is read by the rules of the base`() = assertEquals(
        listOf(Prefix(Disk('C')), Root, normal("x"), normal("a"), normal("b")),
        (windows("C:\\x") / posix("a\\b")).components(),
    )

    private data class Join(val base: String, val child: String)
}
