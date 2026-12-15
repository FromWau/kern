package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class LoneSurrogateNamesTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a path with a lone surrogate is written and read`() {
        if (onlyUtf8NamesHere) return println(ONLY_UTF8_NAMES)
        val path = Path(dir.toString() + "/x" + Char(0xD800) + "y")

        path.writeText("x").assertSuccess()

        assertEquals(Ok("x"), path.readText())
        assertEquals(Ok(listOf(path)), dir.list())
    }

    @Test
    fun `a Writer takes a listed lone surrogate name but not a typed one`() {
        val typed = "a" + Char(0xD800)
        val listed = OsString(typed)

        dir.writer().assertSuccess().use { writer ->
            val problem = RelativePathProblem.BadName(0, listed, NameProblem.UnpairedSurrogate)
            assertEquals(Err(FileError.InvalidRelativePath(dir, listed, problem)), writer.writeText(typed, "x"))
            if (onlyUtf8NamesHere) return println(ONLY_UTF8_NAMES)

            writer.writeText(listed, "x").assertSuccess()
        }

        assertEquals(Ok(listOf(dir / listed)), dir.list())
    }
}
