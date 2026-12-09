package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** [changes] through the JDK's `WatchService`, as on Android and a JVM without inotify through FFM. */
class WatchServiceRenameJvmTest {
    private val dir = scratchDir()
    private val folder = dir / "config"
    private val file = folder / "app.toml"

    @BeforeTest
    fun useTheWatchService() {
        testWatchService.set(true)
    }

    @AfterTest
    fun cleanUp() {
        testWatchService.set(false)
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `the seam opens a WatchService watch`() {
        folder.createDirectories().assertSuccess()
        val watch = openFolderWaker(mapOf(folder to setOf("app.toml")))
        (watch as? FolderWaker)?.close()
        assertEquals("WatchServiceWaker", watch::class.simpleName)
    }

    @Test
    fun `a file where a folder on the way belongs is Missing`() {
        dir.createDirectories().assertSuccess()
        (dir / "config.toml").writeText("a").assertSuccess()

        assertEquals(FolderWatch.Missing, openFolderWaker(mapOf(dir / "config.toml" / "sub" to setOf("app.toml"))))
    }

    @Test
    fun `a write in a folder renamed away and back is answered within a few slices`() = runTest {
        folder.createDirectories().assertSuccess()
        file.writeText("a").assertSuccess()
        withContext(Dispatchers.Default) {
            val answers = Channel<Result<FileInfo, FileError>>(Channel.UNLIMITED)
            // A lookup this rare shows the answer came from the watch, not from the fallback's timer.
            val watch = launch { file.changes(Watch.System(1.hours)).collect { answers.send(it) } }
            try {
                assertEquals(1L, withTimeout(10.seconds) { answers.receive() }.getOrNull()?.size)
                folder.moveTo(dir / "config.old").assertSuccess()
                (dir / "config.old").moveTo(folder).assertSuccess()
                file.writeText("bb").assertSuccess()
                val _ = withTimeout((4 * WAIT_SLICE_MILLIS).milliseconds) {
                    answers.receiveAsFlow().first { it.getOrNull()?.size == 2L }
                }
            } finally {
                watch.cancelAndJoin()
            }
        }
    }
}
