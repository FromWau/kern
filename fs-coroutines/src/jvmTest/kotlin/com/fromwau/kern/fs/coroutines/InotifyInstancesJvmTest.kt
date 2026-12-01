package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.assertSuccess
import java.nio.file.Files
import java.nio.file.Paths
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

class InotifyInstancesJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    /** The descriptors of this process that are inotify instances, each with how many watches it holds. */
    private fun inotifyWatches(): Map<String, Int> = Files.list(Paths.get("/proc/self/fd")).use { fds ->
        fds.toList()
            .filter { fd -> runCatching { Files.readSymbolicLink(fd).toString() }.getOrNull() == "anon_inode:inotify" }
            .associate { fd ->
                val info = runCatching { Files.readString(Paths.get("/proc/self/fdinfo", fd.fileName.toString())) }
                fd.fileName.toString() to info.getOrDefault("").lines().count { it.startsWith("inotify wd:") }
            }
    }

    // Only where the JVM reaches inotify through FFM; elsewhere it watches through the WatchService.
    private val inotifyByFfm = System.getProperty("os.name") == "Linux" && Runtime.version().feature() >= 22

    @Test
    fun `200 watchers in 200 folders share one inotify instance that closes with the last of them`() = runBlocking {
        if (!inotifyByFfm) return@runBlocking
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
        val above = generateSequence(dir) { it.parent }.count()
        val each = "one instance watching each folder, each file and each folder above"
        assertEquals(listOf(400 + above), opened.values.toList(), each)
        assertEquals(before, inotifyWatches().keys, "the instance closes with the last watcher")
    }
}
