package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ListedNamesGoBackTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a name a reader listed reads back the file it names`() {
        dir.writer().assertSuccess().use { writer ->
            writer.writeText("a.txt", "first").assertSuccess()
            writer.writeText("b.txt", "second").assertSuccess()
        }

        dir.reader().assertSuccess().use { reader ->
            val listed = reader.list().assertSuccess()

            assertEquals(listOf(OsString("a.txt"), OsString("b.txt")), listed)
            assertEquals(Ok("first"), reader.readText(listed[0]))
        }
    }

    @Test
    fun `a name a writer listed in a folder writes back below that folder`() {
        dir.writer().assertSuccess().use { writer ->
            writer.writeText("pkgs/a.txt", "old").assertSuccess()
            val listed = writer.list("pkgs").assertSuccess().single()

            writer.writeText(listed, "new").assertSuccess()

            assertEquals(Ok("new"), writer.readText("pkgs/a.txt"))
        }
    }
}
