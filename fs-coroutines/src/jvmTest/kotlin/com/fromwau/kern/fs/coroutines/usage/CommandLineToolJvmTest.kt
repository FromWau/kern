package com.fromwau.kern.fs.coroutines.usage

import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class CommandLineToolJvmTest {
    private val scratch = Files.createTempDirectory("command-line-tool").toFile()

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively()
    }

    @Test
    fun `the command-line tool syncs under the lock in the state folder current names`() {
        val folders = mapOf(
            "HOME" to File(scratch, "home").path,
            "XDG_CONFIG_HOME" to File(scratch, "config").path,
            "XDG_DATA_HOME" to File(scratch, "data").path,
            "XDG_STATE_HOME" to File(scratch, "state").path,
            "XDG_CACHE_HOME" to File(scratch, "cache").path,
            "TMPDIR" to File(scratch, "tmp").path,
            "XDG_RUNTIME_DIR" to null,
        )
        val run = runToEnd(javaCommand("${javaClass.packageName}.CommandLineToolKt"), 120.seconds, folders)
        val output = run.output

        assertEquals(0, run.code, output)
        assertTrue("synced" in output.lines(), output)
        assertTrue(File(scratch, "state/mytool/.sync.lock").isFile, output)
    }
}
