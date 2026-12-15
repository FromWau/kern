package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.readSymlink
import com.fromwau.kern.fs.readText
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.test.support.io
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.SystemFileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** How the one inotify instance of the process holds its watches, on Linux, for native and the JVM alike. */
class InotifyInstancesTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `200 watchers in 200 folders share one inotify instance that closes with the last of them`() = runBlocking {
        if (hostOs != HostOs.Linux) return@runBlocking
        repeat(200) { (dir / "f$it" / "a.txt").writeText("a").assertSuccess() }
        val before = inotifyWatches().keys
        val started = List(200) { CompletableDeferred<Unit>() }

        val collectors = List(200) { index ->
            launch(Dispatchers.Default) {
                FileWatcher(dir / "f$index" / "a.txt").collect { started[index].complete(Unit) }
            }
        }
        withTimeout(30.seconds) { started.forEach { it.await() } }
        val opened = inotifyWatches() - before
        collectors.forEach { it.cancelAndJoin() }

        // Each folder above the 200 is watched once for all of them: the test folder and each one up to the root.
        val above = generateSequence(dir) { it.parentOrNull() }.count()
        val each = "one instance watching each folder, each file and each folder above"
        assertEquals(listOf(400 + above), opened.values.toList(), each)
        assertEquals(before, inotifyWatches().keys, "the instance closes with the last watcher")
    }
}

/** The descriptors of this process that are inotify instances, each with how many watches it holds. */
internal fun inotifyWatches(): Map<String, Int> = SystemFileSystem
    .list(Path("/proc/self/fd").io)
    .map { it.toKernPath() }
    .filter { it.readSymlink().getOrNull()?.toString() == "anon_inode:inotify" }
    .associate { fd ->
        val info = Path("/proc/self/fdinfo", fd.nameOrNull().toString()).readText().getOrNull().orEmpty()
        fd.nameOrNull().toString() to info.lines().count { it.startsWith("inotify wd:") }
    }
