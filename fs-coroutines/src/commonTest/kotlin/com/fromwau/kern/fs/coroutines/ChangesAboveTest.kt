package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.createSymlink
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.switchSymlinkTo
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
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
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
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

    /** Checks that Windows refused [moved], the rename of a folder above a watch, whose handle it holds open below. */
    private fun refusedAboveWatch(moved: EmptyResult<FileError>) {
        val refused = assertIs<FileError.WriteFailed>(assertIs<Result.Error<FileError>>(moved).error)
        assertEquals(SystemCause.Denied, refused.cause)
        println("skipped: Windows refuses to rename a folder holding an open handle")
    }

    @Test
    fun `a folder above swapped for another at its path is answered`() {
        val config = dir / "top" / "mid" / "app.toml"
        config.writeText("a = 1").assertSuccess()
        (dir / "new" / "mid" / "app.toml").writeText("a = 10").assertSuccess()

        watching(config) {
            assertEquals(5, receive())
            val moved = (dir / "top").moveTo(dir / "top.old")
            if (hostOs == HostOs.Windows) return@watching refusedAboveWatch(moved)
            moved.assertSuccess()
            (dir / "new").moveTo(dir / "top").assertSuccess()
            var size = receive()
            while (size != 6L) size = receive()
        }
    }

    @Test
    fun `a write in its folder renamed away and back is answered`() {
        val folder = dir / "config"
        val config = folder / "app.toml"
        config.writeText("a = 1").assertSuccess()

        watching(config) {
            assertEquals(5, receive())
            folder.moveTo(dir / "config.old").assertSuccess()
            (dir / "config.old").moveTo(folder).assertSuccess()
            config.writeText("a = 10").assertSuccess()
            var size = receive()
            while (size != 6L) size = receive()
        }
    }

    @Test
    fun `a folder above the target of a folder link moved away is answered at once`() {
        (dir / "releases" / "v1" / "app.toml").writeText("a = 1").assertSuccess()
        (dir / "app").createDirectories().assertSuccess()
        val current = dir / "app" / "current"
        current.createSymlink(Path("../releases/v1")).assertSuccess()

        watching(current / "app.toml") {
            assertEquals(5, receive())
            val moved = (dir / "releases").moveTo(dir / "old")
            if (hostOs == HostOs.Windows) return@watching refusedAboveWatch(moved)
            moved.assertSuccess()
            // Well inside the safety re-check, so only an event can answer it.
            assertEquals(null, withTimeout(2.seconds) { receive() })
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

    @Test
    fun `a link inside the target of a folder link pointed elsewhere is answered at once`() {
        (dir / "releases" / "v1" / "app.toml").writeText("a = 1").assertSuccess()
        (dir / "releases" / "v2" / "app.toml").writeText("a = 10").assertSuccess()
        (dir / "channels").createDirectories().assertSuccess()
        val stable = dir / "channels" / "stable"
        stable.createSymlink(Path("../releases/v1")).assertSuccess()
        (dir / "app").createDirectories().assertSuccess()
        (dir / "app" / "current").createSymlink(Path("../channels/stable")).assertSuccess()

        watching(dir / "app" / "current" / "app.toml") {
            assertEquals(5, receive())
            stable.switchSymlinkTo(Path("../releases/v2")).assertSuccess()
            // Well inside the safety re-check, so only an event can answer it.
            withTimeout(2.seconds) {
                var size = receive()
                while (size != 6L) size = receive()
            }
        }
    }
}
