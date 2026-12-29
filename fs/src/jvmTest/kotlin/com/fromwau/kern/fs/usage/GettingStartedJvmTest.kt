package com.fromwau.kern.fs.usage

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class GettingStartedJvmTest {
    private val scratch = Files.createTempDirectory("getting-started").toFile()

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively()
    }

    @Test
    fun `getting started writes the default settings into the config folder current names`() {
        val home = File(scratch, "home")
        val folders = mapOf(
            "HOME" to home.path,
            "XDG_CONFIG_HOME" to File(scratch, "config").path,
            "XDG_DATA_HOME" to File(scratch, "data").path,
            "XDG_STATE_HOME" to File(scratch, "state").path,
            "XDG_CACHE_HOME" to File(scratch, "cache").path,
            "TMPDIR" to File(scratch, "tmp").path,
            "XDG_RUNTIME_DIR" to null,
        )
        val run = runToEnd(
            // macOS takes the home from the account, not from HOME, so without this it is the real one.
            javaCommand(GettingStarted::class, jvmArgs = listOf("-Duser.home=${home.path}")),
            120.seconds,
            folders,
        )
        val config = when (hostOs) {
            HostOs.Apple.MacOs -> File(home, "Library/Application Support")
            else -> File(scratch, "config")
        }

        assertEquals(0, run.code, run.output)
        assertEquals("theme = \"light\"", File(config, "myapp/settings.toml").readText())
    }
}
