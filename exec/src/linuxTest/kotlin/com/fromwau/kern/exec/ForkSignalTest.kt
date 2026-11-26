@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.forkprobe.kern_probe_install
import com.fromwau.kern.exec.forkprobe.kern_probe_start_spam
import com.fromwau.kern.exec.forkprobe.kern_probe_stop_spam
import com.fromwau.kern.test.support.runShell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.SIGPIPE
import platform.posix.SIGUSR1
import platform.posix.SIG_IGN
import platform.posix.fcntl
import platform.posix.getenv
import platform.posix.pipe
import platform.posix.read
import platform.posix.readlink
import platform.posix.signal

class ForkSignalTest {
    @Test
    fun `a signal that reaches a child while it starts never runs this process's handler there`() {
        if (getenv(INNER) != null) return stress()
        // Run again in a process group of its own: the stress signals its whole group, which Gradle may share.
        val self = memScoped {
            val buffer = allocArray<ByteVar>(4096)
            val length = readlink("/proc/self/exe", buffer, 4095u).toInt()
            check(length > 0)
            buffer.readBytes(length).decodeToString()
        }
        val exit = runShell("$INNER=1 exec setsid -w ${self.shellQuoted()} --ktest_filter='*ForkSignalTest*' 2>&1", 120.seconds)
        val output = exit.output
        assertEquals(0, exit.code, output)
        assertTrue(output.lines().any { it == "handler runs in children: 0" }, output)
        assertTrue(output.lines().any { it == "children that did not exit 0: 0" }, output)
        assertTrue(output.lines().any { it == "children an ignored SIGPIPE ended: 0" }, output)
    }

    private fun stress() {
        var failed = 0
        val ran = memScoped {
            val ends = allocArray<IntVar>(2)
            check(pipe(ends) == 0)
            check(fcntl(ends[0], F_SETFL, O_NONBLOCK) == 0)
            check(fcntl(ends[1], F_SETFL, O_NONBLOCK) == 0)
            check(kern_probe_install(SIGUSR1, ends[1]) == 0)
            check(kern_probe_start_spam(SIGUSR1) == 0)
            try {
                repeat(500) {
                    val events = Command(listOf("/bin/true")).events()
                    if (events.none { it == ChildEvent.Exited(0) }) failed++
                }
            } finally {
                kern_probe_stop_spam()
            }
            val buffer = allocArray<ByteVar>(4096)
            var total = 0
            while (true) {
                val count = read(ends[0], buffer, 4096u).toInt()
                if (count <= 0) break
                total += count
            }
            total
        }
        println("handler runs in children: $ran")
        // An ignore the children are given a default for: one sent while they start must still be dropped.
        val previous = signal(SIGPIPE, SIG_IGN)
        var ended = 0
        check(kern_probe_start_spam(SIGPIPE) == 0)
        try {
            repeat(500) {
                val events = Command(listOf("/bin/true")).events()
                if (events.none { it == ChildEvent.Exited(0) }) ended++
            }
        } finally {
            kern_probe_stop_spam()
            signal(SIGPIPE, previous)
        }
        println("children an ignored SIGPIPE ended: $ended")
        println("children that did not exit 0: $failed")
    }

    private companion object {
        const val INNER = "KERN_EXEC_FORK_STRESS"
    }
}

/** This string as one shell word, whatever it holds. */
private fun String.shellQuoted(): String = "'" + replace("'", "'\\''") + "'"
