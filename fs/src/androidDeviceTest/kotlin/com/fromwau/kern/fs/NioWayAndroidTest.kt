package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import java.nio.file.FileSystemException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * The java.nio calls Android makes: libcore types only EACCES, ENOENT and EEXIST, so each test hands [nioCall] a bare
 * FileSystemException, as Android raises for any other errno, or goes through a loop, which the JDK raises bare too.
 */
class NioWayAndroidTest {
    private val dir = newTempDir()
    private val file = (dir / "file").writeRaw("f")
    private val loop = (dir / "loop").also { check(createLink(it, it) == null) }

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `an untyped failure under a file is NotFound as ENOTDIR is`() {
        assertEquals(SystemCause.NotFound, bareFailureAt(file / "x").ioCause())
    }

    @Test
    fun `an untyped failure under a link to a file is NotFound`() {
        val link = (dir / "link").also { check(createLink(it, file) == null) }

        assertEquals(SystemCause.NotFound, bareFailureAt(link / "x").ioCause())
    }

    @Test
    fun `an untyped failure at a file written with a trailing slash is NotFound`() {
        assertEquals(SystemCause.NotFound, bareFailureAt(Path("$file/")).ioCause())
    }

    @Test
    fun `an untyped failure through a link to a file written with a trailing slash is NotFound`() {
        val link = (dir / "slashed").also { check(createLink(it, Path("file/")) == null) }

        assertEquals(SystemCause.NotFound, bareFailureAt(link, followLast = true).ioCause())
    }

    @Test
    fun `an untyped failure through links that go round is Loop as ELOOP is`() {
        assertEquals(SystemCause.Loop, bareFailureAt(loop / "x").ioCause())
    }

    @Test
    fun `a loop at the last name is Loop only where the call follows it`() {
        assertEquals(SystemCause.Loop, bareFailureAt(loop, followLast = true).ioCause())
        assertEquals(SystemCause.Other, bareFailureAt(loop, followLast = false).ioCause())
    }

    @Test
    fun `an untyped failure on a plain way keeps the exception java nio threw`() {
        assertIs<FileSystemException>(bareFailureAt(dir / "missing" / "x"))
        assertIs<FileSystemException>(bareFailureAt(file))
    }

    @Test
    fun `a folder pinned through a loop has moved`() {
        assertFailsWith<LevelMoved> { pinFolderByNio(loop / "x") }
    }

    @Test
    fun `the own type under a file is none as ENOTDIR is`() {
        assertNull(ownFileTypeByNio(file / "x"))
    }

    @Test
    fun `the own type through a loop is Loop`() {
        assertEquals(SystemCause.Loop, assertFailsWith<Exception> { ownFileTypeByNio(loop / "x") }.ioCause())
    }

    @Test
    fun `a probe under a file finds it absent`() {
        assertEquals(PathProbe.Absent, probePathByNio(file / "x"))
    }

    @Test
    fun `a probe through a loop is denied for the loop`() {
        val probe = assertIs<PathProbe.Denied>(probePathByNio(loop / "x"))

        assertEquals(SystemCause.Loop, probe.failure.ioCause())
    }

    @Test
    fun `a bare failure of a path running through a file or a link to one is an absent lookup`() {
        val toFile = (dir / "to-file").also { check(createLink(it, file) == null) }

        for (through in listOf(file / "a" / "b", toFile / "a")) {
            assertEquals(PathProbe.Absent, bareFailureAt(through).asProbe())
        }
    }

    @Test
    fun `a bare failure below a folder or a link to one is a denied lookup`() {
        val toFolder = (dir / "to-folder").also { check(createLink(it, dir) == null) }

        for (below in listOf(dir / "missing" / "a", toFolder / "missing" / "a")) {
            val failure = bareFailureAt(below)
            assertIs<FileSystemException>(failure)
            assertEquals(PathProbe.Denied(failure), failure.asProbe())
        }
    }
}
