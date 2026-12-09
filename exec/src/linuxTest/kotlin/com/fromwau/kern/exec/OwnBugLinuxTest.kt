@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.result.assertSuccess
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import platform.posix.closedir
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.readlink
import platform.posix.usleep
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** How a bug in kern's own code while starting a Linux native child is reported: unchanged, with nothing left open. */
class OwnBugLinuxTest {
    private val bug = IllegalStateException("a bug in kern")

    @Test
    fun `a throw while starting the reader thread is rethrown unchanged and closes every descriptor opened`() {
        val before = openPipes()
        val probe: (ChildStep) -> Unit = { if (it == ChildStep.ThreadStart) throw bug }

        assertSame(bug, assertFails { probing(probe) { SystemStarter.start(Command(listOf("/bin/true"))) } })
        assertEquals(before, openPipes())
    }

    @Test
    fun `a throw while starting the stdin thread is rethrown unchanged and closes every descriptor opened`() {
        val before = openPipes()
        val probe: (ChildStep) -> Unit = { if (it == ChildStep.ThreadStart) throw bug }
        val command = Command(listOf("/bin/cat"), stdin = Stdin.Bytes(byteArrayOf(1)))

        assertSame(bug, assertFails { probing(probe) { SystemStarter.start(command) } })
        assertEquals(before, openPipes())
    }

    @Test
    fun `a throw while writing the input is rethrown unchanged from next and closes every descriptor opened`() {
        val before = openPipes()
        val probe: (ChildStep) -> Unit = { if (it == ChildStep.WriteStdin) throw bug }
        val command = Command(listOf("/bin/cat"), stdin = Stdin.Bytes(byteArrayOf(1)))
        val child = probing(probe) { SystemStarter.start(command).assertSuccess() }

        assertSame(bug, assertFails { child.drain() })
        assertEquals(before, awaitOpenPipes(before))
    }
}

/** This process's open pipes once they are [expected], or as they are after five seconds. */
private fun awaitOpenPipes(expected: Map<String, String>): Map<String, String> {
    val deadline = TimeSource.Monotonic.markNow() + 5.seconds
    while (true) {
        val open = openPipes()
        if (open == expected || deadline.hasPassedNow()) return open
        usleep(10_000u)
    }
}

/** Runs [start] with [probe] as the [testProbe] of the children it starts. */
private fun <T> probing(probe: (ChildStep) -> Unit, start: () -> T): T {
    testProbe.store(probe)
    try {
        return start()
    } finally {
        testProbe.store(null)
    }
}

/** This process's open pipes and eventfds, as `/proc/self/fd` names them, by descriptor. */
private fun openPipes(): Map<String, String> = memScoped {
    val folder = checkNotNull(opendir("/proc/self/fd")) { "no /proc/self/fd" }
    val found = mutableMapOf<String, String>()
    val target = allocArray<ByteVar>(256)
    try {
        while (true) {
            val name = readdir(folder)?.pointed?.d_name?.toKString() ?: break
            val length = readlink("/proc/self/fd/$name", target, 256u).toInt()
            if (length <= 0) continue
            val link = target.readBytes(length).decodeToString()
            if (link.startsWith("pipe:") || link == "anon_inode:[eventfd]") found[name] = link
        }
    } finally {
        closedir(folder)
    }
    found
}
