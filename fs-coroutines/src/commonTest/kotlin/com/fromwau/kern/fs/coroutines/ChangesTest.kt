package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.WriteMode
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.delete
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.permissions
import com.fromwau.kern.fs.readSymlink
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.test.support.io
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.files.SystemFileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// These wait for the real operating system's events, so they run on Dispatchers.Default in real time.
class ChangesTest {
    private val dir = scratchDir()
    private val file = dir / "app.toml"

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    private class Answers(private val channel: ReceiveChannel<Result<FileInfo, FileError>>) {
        /** The next answer, failing the test when none comes in time. */
        suspend fun next(): Result<FileInfo, FileError> = withTimeout(10.seconds) { channel.receive() }

        /** Waits for an answer [matching], skipping those before it, such as an info a lookup racing a delete saw. */
        suspend fun until(matching: (Result<FileInfo, FileError>) -> Boolean) {
            val _ = withTimeout(10.seconds) { channel.receiveAsFlow().first(matching) }
        }

        /** The answer that came within [wait], or null. */
        suspend fun within(wait: Duration): Result<FileInfo, FileError>? = withTimeoutOrNull(wait) { channel.receive() }
    }

    // The system's watch where it watches folders here, else lookups, as on the JVM on macOS.
    private val systemOrPoll = (openFolderWaker(mapOf(dir to setOf(OsString("app.toml")))) as? FolderWaker)
        ?.use { Watch.System() }
        ?: Watch.Poll(1.seconds)

    private fun watching(
        path: Path = file,
        watch: Watch = systemOrPoll,
        block: suspend Answers.() -> Unit,
    ) = runTest {
        withContext(Dispatchers.Default) {
            coroutineScope {
                val channel = Channel<Result<FileInfo, FileError>>(Channel.UNLIMITED)
                val collector = launch { path.changes(watch).collect { channel.send(it) } }
                try {
                    Answers(channel).block()
                } finally {
                    collector.cancelAndJoin()
                }
            }
        }
    }

    private fun Result<FileInfo, FileError>.size(): Long = assertSuccess().size

    private fun sizeIs(bytes: Long): (Result<FileInfo, FileError>) -> Boolean =
        { it is Result.Success && it.value.size == bytes }

    @Test
    fun `the first answer is the file info at once`() {
        file.writeText("a = 1").assertSuccess()

        watching {
            assertEquals(5, next().size())
        }
    }

    @Test
    fun `the first answer for a missing file is NotFound`() = watching {
        assertEquals(Err(FileError.NotFound(file)), next())
    }

    @Test
    fun `a write by rename that changes the size is the next answer`() {
        file.writeText("a = 1").assertSuccess()

        watching {
            assertEquals(5, next().size())
            file.writeText("a = 10").assertSuccess()
            until(sizeIs(6))
        }
    }

    @Test
    fun `a mode change of a watched folder gives no answer and a file edit answers its new info`() {
        if (dir.permissions().assertSuccess() == null) return
        file.writeText("a = 1").assertSuccess()

        watching {
            assertEquals(5, next().size())
            dir.chmod(0b111_111_111).assertSuccess()
            dir.chmod(0b111_101_101).assertSuccess()
            assertNull(within(500.milliseconds))

            file.writeText("a = 10").assertSuccess()
            assertEquals(6, next().size())
        }
    }

    @Test
    fun `a write in place that changes the size is the next answer`() {
        file.writeText("a = 1").assertSuccess()

        watching {
            assertEquals(5, next().size())
            file.writeText("a = 10", mode = WriteMode.InPlace).assertSuccess()
            until(sizeIs(6))
        }
    }

    @Test
    fun `a file in a folder whose name is not text is watched by the bytes of both names`() {
        if (hostOs in setOf(HostOs.MacOs, HostOs.Ios, HostOs.TvOs, HostOs.WatchOs)) {
            return println("skipped: APFS takes only names in UTF-8")
        }
        // `caf`, the byte E9 and `.txt`, which a Windows host cannot hold, and `caf`, a lone surrogate and `.txt`.
        val names = listOfNotNull(
            OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x2E, 0x74, 0x78, 0x74)),
            OsString("caf" + Char(0xD800) + ".txt"),
        )
        for (name in names) {
            val odd = dir / name / name
            (dir / name).createDirectories().assertSuccess()

            watching(odd) {
                assertEquals(Err(FileError.NotFound(odd)), next())
                odd.writeText("a = 1").assertSuccess()
                until(sizeIs(5))
                odd.delete().assertSuccess()
                until { it == Err(FileError.NotFound(odd)) }
            }
        }
    }

    @Test
    fun `an atomic replace by rename is the next answer`() {
        file.writeText("a = 1").assertSuccess()

        watching {
            assertEquals(5, next().size())
            file.writeText("a = 100", mode = WriteMode.Replace).assertSuccess()
            until(sizeIs(7))
        }
    }

    @Test
    fun `a chmod is an answer with the new permissions`() {
        file.writeText("a = 1").assertSuccess()
        file.chmod(0b110_100_100).assertSuccess()

        watching {
            val before = next().assertSuccess()
            // Windows keeps no permission bits to change.
            if (before.permissions == null) return@watching
            file.chmod(0b110_000_000).assertSuccess()
            val after = next().assertSuccess()
            assertNotEquals(before.permissions, after.permissions)
            assertEquals(before.size, after.size)
        }
    }

    @Test
    fun `a delete is NotFound once and a file made again is info once more`() {
        file.writeText("a = 1").assertSuccess()

        watching {
            assertEquals(5, next().size())
            file.delete().assertSuccess()
            until { it == Err(FileError.NotFound(file)) }
            file.writeText("a = 10").assertSuccess()
            assertEquals(6, next().size())
        }
    }

    @Test
    fun `nothing comes while nothing changes`() {
        file.writeText("a = 1").assertSuccess()
        val sibling = dir / "other.toml"

        watching {
            assertEquals(5, next().size())
            sibling.writeText("b = 1").assertSuccess()
            assertNull(within(500.milliseconds))
        }
    }

    @Test
    fun `two quick writes end with an answer for the last`() {
        file.writeText("a = 1").assertSuccess()

        watching {
            assertEquals(5, next().size())
            file.writeText("a = 10").assertSuccess()
            file.writeText("a = 100").assertSuccess()
            until(sizeIs(7))
        }
    }

    @Test
    fun `a file whose folder is missing at the start is NotFound and then its info once both are made`() {
        val folder = dir / "config"
        val config = folder / "app.toml"

        watching(config) {
            assertEquals(Err(FileError.NotFound(config)), next())
            folder.createDirectories().assertSuccess()
            config.writeText("a = 1").assertSuccess()
            assertEquals(5, next().size())
            config.writeText("a = 10").assertSuccess()
            until(sizeIs(6))
        }
    }

    @Test
    fun `a file whose folder is deleted is NotFound and then its info once both are back`() {
        val folder = dir / "config"
        val config = folder / "app.toml"
        config.writeText("a = 1").assertSuccess()

        watching(config) {
            assertEquals(5, next().size())
            folder.deleteRecursively().assertSuccess()
            until { it == Err(FileError.NotFound(config)) }
            config.writeText("a = 10").assertSuccess()
            assertEquals(6, next().size())
            config.writeText("a = 100").assertSuccess()
            until(sizeIs(7))
        }
    }

    @Test
    fun `a file whose folder is moved away is NotFound and then its info once both are back`() {
        val folder = dir / "config"
        val config = folder / "app.toml"
        config.writeText("a = 1").assertSuccess()

        watching(config) {
            assertEquals(5, next().size())
            folder.moveTo(dir / "moved").assertSuccess()
            assertEquals(Err(FileError.NotFound(config)), next())
            config.writeText("a = 10").assertSuccess()
            assertEquals(6, next().size())
            config.writeText("a = 100").assertSuccess()
            until(sizeIs(7))
        }
    }

    @Test
    fun `a file where a folder on the way belongs is waited for until the folder is made`() {
        val a = dir / "a"
        val config = a / "b" / "app.toml"
        a.writeText("not a folder").assertSuccess()

        watching(config) {
            val _ = next()
            a.delete().assertSuccess()
            config.writeText("a = 1").assertSuccess()
            until(sizeIs(5))
        }
    }

    @Test
    fun `cancelling the collection closes what it watched with`() {
        if (openWatchDescriptors() == null) return
        file.writeText("a = 1").assertSuccess()
        // A first watch opens what the runtime opens once and keeps.
        watching { val _ = next() }
        val before = openWatchDescriptors()

        watching {
            assertEquals(5, next().size())
            assertNotEquals(before, openWatchDescriptors())
        }

        assertEquals(before, openWatchDescriptors())
    }
}

/**
 * How many descriptors a system watch could be holding open, or null where they cannot be listed. Open descriptors
 * are listed on Linux, for native and the JVM alike.
 */
internal fun openWatchDescriptors(): Int? {
    val descriptors = Path("/proc/self/fd")
    if (!SystemFileSystem.exists(descriptors.io)) return null
    return SystemFileSystem.list(descriptors.io).map { it.toKernPath() }.count {
        !runtimeOpensDescriptors || it.readSymlink().getOrNull()?.toString() == "anon_inode:inotify"
    }
}

/** Whether the runtime's own threads open and close descriptors while a test runs, as the JVM's do. */
internal expect val runtimeOpensDescriptors: Boolean
