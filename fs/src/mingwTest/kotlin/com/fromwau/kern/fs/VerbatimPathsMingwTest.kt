package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.map
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** A path behind `\\?\` names exactly the file it spells, as Windows documents for that prefix. */
class VerbatimPathsMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a verbatim path keeps a trailing dot and space`() {
        assertEquals("\\\\?\\C:\\x\\a.", Path("\\\\?\\C:\\x\\a.").windowsName())
        assertEquals("\\\\?\\C:\\x\\b ", Path("\\\\?\\C:\\x\\b ").windowsName())
    }

    @Test
    fun `a verbatim path keeps a device name as a file name`() {
        assertEquals("\\\\?\\C:\\x\\CON", Path("\\\\?\\C:\\x\\CON").windowsName())
    }

    @Test
    fun `a verbatim path keeps a slash as part of its last name`() {
        assertEquals("\\\\?\\C:\\x\\a/b", Path("\\\\?\\C:\\x\\a/b").windowsName())
    }

    @Test
    fun `a plain path has each slash turned into a backslash behind the verbatim prefix`() {
        assertEquals("\\\\?\\C:\\x\\a\\b", Path("C:/x/a/b").windowsName())
    }

    @Test
    fun `a name joined to a verbatim folder is one more name`() {
        assertEquals("\\\\?\\C:\\x\\a.", (Path("\\\\?\\C:\\x") / "a.").windowsName())
    }

    @Test
    fun `a file written behind the verbatim prefix keeps its trailing dot`() {
        val file = Path(dir.windowsName()) / "a."
        file.writeText("one").assertSuccess()

        val listed = checkNotNull(file.parentOrNull()).list()
        assertEquals(Ok(listOf("a.")), listed.map { paths -> paths.map { it.nameOrEmpty().toString() } })
        assertEquals(Ok("one"), file.readText())
        assertFalse(Path(dir, "a").exists())
        file.delete().assertSuccess()
        assertEquals(Ok(emptyList()), dir.list())
    }
}
