package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.WriteMode
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.hardLinkTo
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.io
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.linuxNumber
import com.fromwau.kern.test.support.runToEnd
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.SystemFileSystem

class FolderWakerJvmTest {
    @Test
    fun `a folder is watched everywhere but macOS`() {
        val dir = scratchDir()
        try {
            val watch = openFolderWaker(mapOf(dir to setOf(OsString("app.toml"))))
            (watch as? FolderWaker)?.close()
            assertEquals(!System.getProperty("os.name").startsWith("Mac"), watch is FolderWaker)
        } finally {
            SystemFileSystem.delete(dir.io)
        }
    }

    @Test
    fun `a folder that is not there is Missing everywhere but macOS`() {
        val dir = scratchDir()
        try {
            val watch = openFolderWaker(mapOf(dir / "missing" to setOf(OsString("app.toml"))))
            if (System.getProperty("os.name").startsWith("Mac")) {
                assertIs<WatchRefusal>(watch)
            } else {
                assertEquals(FolderWatch.Missing, watch)
            }
        } finally {
            SystemFileSystem.delete(dir.io)
        }
    }

    @Test
    fun `a folder made and removed while its watch opens is never Refused`() {
        if (System.getProperty("os.name").startsWith("Mac")) return
        val dir = scratchDir()
        val folder = File((dir / "config").toString())
        val stop = AtomicBoolean(false)
        val toggler = thread {
            while (!stop.get()) {
                val _ = folder.mkdir()
                val _ = folder.delete()
            }
        }
        try {
            repeat(2_000) { _ ->
                val watch = openFolderWaker(mapOf(dir / "config" to setOf(OsString("app.toml"))))
                (watch as? FolderWaker)?.close()
                assertTrue(watch !is WatchRefusal, "refused: $watch")
            }
        } finally {
            stop.set(true)
            toggler.join()
            dir.deleteRecursively().assertSuccess()
        }
    }

    @Test
    fun `a change to the folder's own mode wakes the watch to look`() = runBlocking {
        val dir = scratchDir()
        try {
            val waker = openFolderWaker(mapOf(dir to setOf(OsString("app.toml")))) as? FolderWaker ?: return@runBlocking
            waker.use {
                dir.chmod(0b111_000_000).assertSuccess()
                assertEquals(Wake.Look, withTimeout(10.seconds) { it.next(WatchWaits) })
            }
        } finally {
            SystemFileSystem.delete(dir.io)
        }
    }

    @Test
    fun `a write to the watched file wakes the watch as a change to it`() = runBlocking {
        val dir = scratchDir()
        try {
            val waker = openFolderWaker(mapOf(dir to setOf(OsString("app.toml")))) as? FolderWaker ?: return@runBlocking
            waker.use {
                (dir / "app.toml").writeText("a = 1").assertSuccess()
                assertEquals(Wake.Changed, withTimeout(10.seconds) { it.next(WatchWaits) })
            }
        } finally {
            dir.deleteRecursively().assertSuccess()
        }
    }

    // inotify hands each name over as the file system's bytes, which must match the watched name's.
    @Test
    fun `a write to a watched file with a non-ASCII name in a non-ASCII folder wakes the watch as a change`() =
        runBlocking {
            val dir = scratchDir() / "Jürgen"
            dir.createDirectories().assertSuccess()
            try {
                val watch = openFolderWaker(mapOf(dir to setOf(OsString("größe.toml"))))
                val waker = watch as? FolderWaker ?: return@runBlocking
                waker.use {
                    (dir / "größe.toml").writeText("a = 1").assertSuccess()
                    assertEquals(Wake.Changed, withTimeout(10.seconds) { it.next(WatchWaits) })
                }
            } finally {
                dir.parentOrNull()?.deleteRecursively()?.assertSuccess()
            }
        }

    @Test
    fun `a write to another file in the folder does not wake the watch as a change`() = runBlocking {
        val dir = scratchDir()
        try {
            val waker = openFolderWaker(mapOf(dir to setOf(OsString("app.toml")))) as? FolderWaker ?: return@runBlocking
            waker.use {
                (dir / "log.txt").writeText("started").assertSuccess()
                assertNotEquals(Wake.Changed, withTimeout(10.seconds) { it.next(WatchWaits) })
            }
        } finally {
            dir.deleteRecursively().assertSuccess()
        }
    }

    @Test
    fun `a write through a hard link in another folder wakes the watch as a change where inotify is reached by FFM`() =
        runBlocking {
            val dir = scratchDir()
            try {
                val file = dir / "app.toml"
                file.writeText("a = 1").assertSuccess()
                val other = dir / "elsewhere" / "app-link.toml"
                other.hardLinkTo(file).assertSuccess()
                val waker = openFolderWaker(mapOf(dir to setOf(OsString("app.toml")))) as FolderWaker
                waker.use {
                    other.writeText("a = 10", mode = WriteMode.InPlace).assertSuccess()
                    assertEquals(Wake.Changed, it.nextNews())
                }
            } finally {
                dir.deleteRecursively().assertSuccess()
            }
        }

    @Test
    fun `an open for writing closed unchanged wakes the watch as a change where inotify is reached by FFM`() =
        runBlocking {
            val dir = scratchDir()
            try {
                val file = dir / "app.toml"
                file.writeText("a = 1").assertSuccess()
                val waker = openFolderWaker(mapOf(dir to setOf(OsString("app.toml")))) as FolderWaker
                waker.use {
                    java.io.FileOutputStream(file.toString(), true).close()
                    assertEquals(Wake.Changed, it.nextNews())
                }
            } finally {
                dir.deleteRecursively().assertSuccess()
            }
        }

    @Test
    fun `an entry made in a watched folder wakes the watch as a change to it where inotify is reached by FFM`() =
        runBlocking {
            val dir = scratchDir()
            try {
                val sub = (dir / "sub").also { it.createDirectories().assertSuccess() }
                val waker = openFolderWaker(mapOf(dir to setOf(OsString("sub")))) as FolderWaker
                waker.use {
                    (sub / "entry").createDirectories().assertSuccess()
                    assertEquals(Wake.Changed, it.nextNews())
                }
            } finally {
                dir.deleteRecursively().assertSuccess()
            }
        }

    @Test
    fun `a folder this user may not read is refused as Denied with its errno where inotify is reached by FFM`() {
        val dir = scratchDir()
        val locked = dir / "locked"
        try {
            locked.createDirectories().assertSuccess()
            locked.chmod(0).assertSuccess()
            // Root reads it anyway, which leaves nothing to observe.
            if (File(locked.toString()).canRead()) return

            val watch = openFolderWaker(mapOf(locked to setOf(OsString("app.toml"))))

            assertEquals(WatchRefusal(SystemCause.Denied, Errno.EACCES.linuxNumber), watch)
        } finally {
            locked.chmod(0b111_000_000).assertSuccess()
            dir.deleteRecursively().assertSuccess()
        }
    }

    @Test
    fun `a JDK that denies native access watches through the WatchService`() {
        // --illegal-native-access is there from Java 24 on.
        if (Runtime.version().feature() < 24) return
        val dir = scratchDir()
        try {
            val denied = listOf("--illegal-native-access=deny")
            val run = runToEnd(javaCommand(OpenFolderWaker::class, dir.toString(), jvmArgs = denied))

            assertEquals(0, run.code, run.output)
            assertEquals("WatchServiceWaker", run.output.lines().last { it.isNotBlank() }, run.output)
        } finally {
            SystemFileSystem.delete(dir.io)
        }
    }
}

/** Opens a watch on the folder named by its one argument in a JVM of its own and prints the kind of watch it got. */
object OpenFolderWaker {
    @JvmStatic
    fun main(args: Array<String>) {
        val watch = openFolderWaker(mapOf(Path(args.single()) to setOf(OsString("app.toml"))))
        println(watch::class.simpleName)
        (watch as? FolderWaker)?.close()
    }
}
