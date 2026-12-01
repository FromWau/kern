package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.createSymlink
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.switchSymlinkTo
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** A move on the way to a watched file, above its folder, is answered by the system's watch. */
class ChangesAboveTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    /** Collects [path]'s changes under the system's watch while [block] runs, with each answer's size. */
    private fun watching(
        path: Path,
        block: suspend Channel<Long?>.() -> Unit,
    ) = runBlocking {
        withContext(Dispatchers.Default) {
            coroutineScope {
                val sizes = Channel<Long?>(Channel.UNLIMITED)
                val collector = launch {
                    path.changes(Watch.System()).collect { answer: Result<FileInfo, FileError> ->
                        sizes.send((answer as? Result.Success)?.value?.size)
                    }
                }
                try {
                    withTimeout(5.seconds) { sizes.block() }
                } finally {
                    collector.cancelAndJoin()
                }
            }
        }
    }

    @Test
    fun `a folder above swapped for another at its path is answered`() {
        val config = dir / "top" / "mid" / "app.toml"
        config.writeText("a = 1").assertSuccess()
        (dir / "new" / "mid" / "app.toml").writeText("a = 10").assertSuccess()

        watching(config) {
            assertEquals(5, receive())
            (dir / "top").moveTo(dir / "top.old").assertSuccess()
            (dir / "new").moveTo(dir / "top").assertSuccess()
            var size = receive()
            while (size != 6L) size = receive()
        }
    }

    @Test
    fun `a folder link on the way pointed elsewhere is answered`() {
        (dir / "releases" / "v1" / "app.toml").writeText("a = 1").assertSuccess()
        (dir / "releases" / "v2" / "app.toml").writeText("a = 10").assertSuccess()
        (dir / "app").createDirectories().assertSuccess()
        val current = dir / "app" / "current"
        current.createSymlink(Path("../releases/v1")).assertSuccess()

        watching(current / "app.toml") {
            assertEquals(5, receive())
            current.switchSymlinkTo(Path("../releases/v2")).assertSuccess()
            var size = receive()
            while (size != 6L) size = receive()
        }
    }
}
