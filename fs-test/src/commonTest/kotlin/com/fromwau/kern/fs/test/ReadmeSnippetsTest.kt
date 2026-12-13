package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.readText
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The README's quick start `ConfigTest`, as written there. */
class ReadmeSnippetsTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `the quick start loads a config only its owner may read from a scratch folder`() {
        if (!chmodHere) return println(NO_CHMOD)
        val config = dir / "app.toml"
        config.writeText("a = 1").assertSuccess()
        config.chmod(0b110_000_000).assertSuccess()

        assertEquals(Ok("a = 1"), config.readText())
    }
}
