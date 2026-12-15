package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Each name here is `caf` and a byte Windows' UTF-16 would spell as U+FFFD, so it would reach the file `caf` U+FFFD. */
class NotWtf8NamesMingwTest {
    private val dir = newTempDir()
    private val replaced = (dir / "caf${Char(0xFFFD)}").writeRaw("theirs")

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    private fun notWtf8(last: Int) = OsString.fromSystemBytes(byteArrayOf(0x63, 0x61, 0x66, last.toByte()))

    private fun named(last: Int) = dir / notWtf8(last)

    @Test
    fun `a write to a name that is not WTF-8 is InvalidName and leaves the replaced name alone`() {
        val path = named(0xE9)

        assertEquals(Err(FileError.InvalidName(path, NameProblem.NotWtf8)), path.writeText("mine"))
        assertEquals("theirs", replaced.readRaw())
    }

    @Test
    fun `a read of a name that is not WTF-8 is InvalidName rather than the replaced name`() {
        val path = named(0xE8)

        assertEquals(Err(FileError.InvalidName(path, NameProblem.NotWtf8)), path.readText())
    }

    @Test
    fun `a delete of a name that is not WTF-8 is InvalidName and leaves the replaced name alone`() {
        val path = named(0xE9)

        assertEquals(Err(FileError.InvalidName(path, NameProblem.NotWtf8)), path.delete())
        assertEquals("theirs", replaced.readRaw())
    }

    @Test
    fun `a Writer making a name that is not WTF-8 is InvalidRelativePath and leaves the replaced name alone`() {
        val name = notWtf8(0xE9)

        val refused = dir.writer().assertSuccess().use { writer ->
            writer.writeBytes(name, byteArrayOf(1)).assertError<FileError.InvalidRelativePath>()
        }

        assertEquals(RelativePathProblem.BadName(0, name, NameProblem.NotWtf8), refused.problem)
        assertEquals("theirs", replaced.readRaw())
    }
}
