package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.createSymlink
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class InotifyInstancesLinuxTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `a chain of 40 links over 41 folders is one inotify instance on each folder the file and each folder above`() =
        runBlocking {
            (dir / "dotfiles" / "app.toml").writeText("a = 1").assertSuccess()
            repeat(40) { index ->
                val next = if (index == 39) "../dotfiles/app.toml" else "../f${index + 1}/app.toml"
                (dir / "f$index").createDirectories().assertSuccess()
                (dir / "f$index" / "app.toml").createSymlink(Path(next)).assertSuccess()
            }
            val before = inotifyWatches().keys
            val watching = CompletableDeferred<Map<String, Int>>()

            val collector = launch(Dispatchers.Default) {
                (dir / "f0" / "app.toml").changes(Watch.System()).collect {
                    watching.complete(inotifyWatches() - before)
                }
            }
            val opened = withTimeout(10.seconds) { watching.await() }
            collector.cancelAndJoin()

            // The folders above the 41 are the test folder and each one up to the root.
            assertEquals(listOf(42 + generateSequence(dir) { it.parentOrNull() }.count()), opened.values.toList())
        }

    @Test
    fun `a missing folder among several leaves no inotify instance open`() {
        val before = inotifyWatches().keys

        val watch = openFolderWaker(
            mapOf(dir to setOf(OsString("app.toml")), dir / "missing" to setOf(OsString("app.toml"))),
        )

        assertEquals(FolderWatch.Missing, watch)
        assertEquals(before, inotifyWatches().keys)
    }
}
