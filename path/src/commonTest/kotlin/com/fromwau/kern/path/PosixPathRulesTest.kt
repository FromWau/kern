package com.fromwau.kern.path

import com.fromwau.kern.path.Component.Root
import kotlin.math.sign
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class PosixPathRulesTest {
    @Test
    fun `components and roots follow Rust on the POSIX flavour`() {
        for (row in posixQueries) {
            val path = posix(row.text)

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
    fun `a POSIX path starts in the working directory unless a slash leads it`() {
        val inWorkingDirectory = listOf("", "a", ".", "../a", "C:", "\\a", "\\\\server\\share")

        assertEquals(inWorkingDirectory, inWorkingDirectory.filter { posix(it).startsInWorkingDirectory })
        assertEquals(emptyList(), listOf("/", "/a", "//a").filter { posix(it).startsInWorkingDirectory })
    }

    @Test
    fun `names parents stems and extensions follow Rust on the POSIX flavour`() {
        for (row in posixQueries) {
            val path = posix(row.text)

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
    fun `a path naming no entry has no name`() {
        val paths = listOf("", ".", "..", "a/..", "/").map(::posix)

        assertEquals(listOf(null, null, null, null, null), paths.map { it.nameOrNull() })
    }

    @Test
    fun `a trailing separator or dot still names the entry`() {
        assertEquals(OsString("b"), posix("a/b/").nameOrNull())
        assertEquals(OsString("b"), posix("a/b/.").nameOrNull())
    }

    @Test
    fun `the parent of a single name is the empty path and a root has none`() {
        assertEquals(listOf("", "a", "a"), listOf("a", "a/..", "a/./b").map { posix(it).parentOrNull()?.toString() })
        assertNull(posix("/").parentOrNull())
        assertNull(posix("").parentOrNull())
    }

    @Test
    fun `a parent keeps the flavour`() = assertEquals(Flavour.Posix, posix("a/b").parentOrNull()?.flavour)

    @Test
    fun `ancestors run from the path to its first component`() =
        assertEquals(listOf("a/b", "a", ""), posix("a/b").ancestors().map { it.toString() }.toList())

    @Test
    fun `stem and extension split at the last dot as Rust does`() {
        val texts = listOf("a.tar.gz", ".bashrc", "foo.", "...")

        assertEquals(listOf("a.tar", ".bashrc", "foo", ".."), texts.map { posix(it).stemOrNull()?.toString() })
        assertEquals(listOf("gz", null, "", ""), texts.map { posix(it).extensionOrNull()?.toString() })
    }

    @Test
    fun `a name is a copy the path does not share`() {
        val path = posix("a/b")

        path.nameOrNull()!!.units[0] = 'x'.code.toByte()

        assertEquals(OsString("b"), path.nameOrNull())
    }

    @Test
    fun `a backslash and a drive are name characters on POSIX`() {
        assertEquals(listOf(normal("a\\b")), posix("a\\b").components())
        assertEquals(listOf(normal("C:"), normal("x")), posix("C:/x").components())
        assertFalse(posix("C:\\").isAbsolute)
    }

    @Test
    fun `a leading double slash is the root on POSIX`() = assertEquals(
        listOf(Root, normal("server"), normal("share"), normal("x")),
        posix("//server/share/x").components(),
    )

    @Test
    fun `the text is kept as written`() {
        val notText = Path(OsString.fromSystemBytes(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())), Flavour.Posix)

        assertEquals(OsString("a/./b"), posix("a/./b").toOsString())
        assertEquals("a//b/", posix("a//b/").toStringOrNull())
        assertNull(notText.toStringOrNull())
    }

    @Test
    fun `equality and order follow Rust on the POSIX flavour`() {
        for (row in posixPairs) {
            val left = posix(row.left)
            val right = posix(row.right)

            assertEquals(
                listOf(row.equal, row.order),
                listOf(left == right, left.compareTo(right).sign),
                row.toString(),
            )
        }
    }

    @Test
    fun `prefixes suffixes and rests follow Rust on the POSIX flavour`() {
        for (row in posixStrips) {
            val path = posix(row.path)
            val base = posix(row.base)

            assertEquals(
                listOf(row.rest, row.startsWith),
                listOf(path.relativeToOrNull(base)?.toString(), path.startsWith(base)),
                row.toString(),
            )
        }
        for (row in posixEnds) assertEquals(row.endsWith, posix(row.path).endsWith(posix(row.child)), row.toString())
    }

    @Test
    fun `lexical normalisation follows Rust on the POSIX flavour`() {
        for (row in posixQueries) assertEquals(row.normalized, posix(row.text).normalizedOrNull()?.toString(), row.text)
    }

    @Test
    fun `equality ignores repeated and trailing separators and inner dots`() {
        assertEquals(listOf(posix("a//b"), posix("a/b/"), posix("a/./b")), List(3) { posix("a/b") })
        assertEquals(posix("/a"), posix("//a"))
        assertEquals(listOf(false, false, false), listOf("./a", "a/b/..", "A").map { posix(it) == posix("a") })
    }

    @Test
    fun `a rest below a base keeps a parent component`() =
        assertEquals(posix("../b"), posix("/a/../b").relativeToOrNull(posix("/a")))

    @Test
    fun `the empty base is a prefix of every path`() =
        assertEquals(posix("/a"), posix("/a").relativeToOrNull(posix("")))

    @Test
    fun `a whole component must match to start a path`() = assertFalse(posix("/ab").startsWith(posix("/a")))

    @Test
    fun `normalising never climbs above the start`() {
        val paths = listOf("../a", "/..", "a/../..", "/a/../..").map(::posix)

        assertEquals(listOf(null, null, null, null), paths.map { it.normalizedOrNull() })
    }

    @Test
    fun `a rest drops trailing separators and inner dots`() {
        assertEquals("b", posix("a/b/").relativeToOrNull(posix("a")).toString())
        assertEquals("b", posix("a/./b").relativeToOrNull(posix("a")).toString())
    }

    @Test
    fun `joins and derived paths follow Rust on the POSIX flavour`() {
        for (row in posixJoins) assertEquals(OsString(row.result), (posix(row.base) / row.child).toOsString(), "$row")
        for (row in posixWithNames) {
            assertEquals(OsString(row.result), posix(row.base).withName(row.child).toOsString(), "$row")
        }
        for (row in posixWithExtensions) {
            assertEquals(OsString(row.result), posix(row.base).withExtension(row.child).toOsString(), "$row")
        }
    }

    @Test
    fun `a parent joined with the name is the path again on the POSIX flavour`() {
        for (row in posixQueries) {
            val path = posix(row.text)
            val parent = path.parentOrNull() ?: continue
            val name = path.nameOrNull() ?: continue

            assertEquals(path, parent / name, row.text)
        }
    }

    @Test
    fun `an absolute child replaces the base`() = assertEquals(OsString("/b"), (posix("a") / "/b").toOsString())

    @Test
    fun `joining nothing adds a separator`() = assertEquals(OsString("a/"), (posix("a") / "").toOsString())

    @Test
    fun `the empty path joins as nothing`() = assertEquals(OsString("b"), (posix("") / "b").toOsString())

    @Test
    fun `a join keeps the base flavour`() = assertEquals(Flavour.Posix, (posix("a") / windows("b")).flavour)

    @Test
    fun `a new extension follows the stem of a name starting with two dots`() =
        assertEquals(OsString("a/..md"), posix("a/..y").withExtension("md").toOsString())

    @Test
    fun `an extension holding a separator is appended as written`() =
        assertEquals(OsString("a/b.x/y"), posix("a/b").withExtension("x/y").toOsString())
}
