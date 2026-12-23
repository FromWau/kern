package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.result.assertSuccess
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A file made in place of one of another group, which only a user of two groups can test. */
class FileAccessJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a new file is given the group of the old one with its rights`() {
        val group = otherGroupOrNull() ?: return println("skipped: this user has one group")
        val old = (dir / "old").writeRaw("")
        Files.setAttribute(Paths.get(old.toString()), "unix:gid", group)
        old.chmod(0b110_100_000).assertSuccess()

        val made = dir / "new"
        old.openAppend().assertSuccess().use { kept ->
            old.delete().assertSuccess()
            made.openAppendPrivately().assertSuccess().use { it.giveAccess(checkNotNull(kept.access())) }
        }

        made.assertPermissions(0b110_100_000)
        assertEquals(group, Files.getAttribute(Paths.get(made.toString()), "unix:gid"))
    }
}
