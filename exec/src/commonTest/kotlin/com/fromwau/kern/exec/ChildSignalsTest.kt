package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.linuxNumber
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

// Linux's numbers, on every architecture kern:exec builds for.
private const val SIGHUP = 1
private const val SIGINT = 2
private const val SIGUSR1 = 10
private const val SIGPIPE = 13
private const val SIGALRM = 14
private const val SIGCHLD = 17
private const val SIGXFSZ = 25

class ChildSignalsTest {
    @Test
    fun `a child gets SIGPIPE at its default action even when this process ignores it`() {
        val ignored = withSignalIgnored(SIGPIPE) { childSignals("SigIgn") }

        assertFalse(ignored.has(SIGPIPE), "SigIgn ${ignored.toString(16)}")
    }

    @Test
    fun `a child starts with the signals the starting thread blocks still blocked as exec keeps them`() {
        // Neither is one the JVM unblocks in each new thread, as it does SIGTERM, so both reach the starting thread.
        val blocked = withSignalBlocked(SIGUSR1) { withSignalBlocked(SIGALRM) { childSignals("SigBlk") } }

        assertTrue(blocked.has(SIGUSR1) && blocked.has(SIGALRM), "SigBlk ${blocked.toString(16)}")
    }

    @Test
    fun `a SIGHUP this process ignores stays ignored in a child as under nohup`() {
        val ignored = withSignalIgnored(SIGHUP) { childSignals("SigIgn") }

        assertTrue(ignored.has(SIGHUP), "SigIgn ${ignored.toString(16)}")
    }

    @Test
    fun `a SIGINT this process ignores stays ignored in a child as in a background job`() {
        val ignored = withSignalIgnored(SIGINT) { childSignals("SigIgn") }

        assertTrue(ignored.has(SIGINT), "SigIgn ${ignored.toString(16)}")
    }

    @Test
    fun `a child gets SIGXFSZ at its default action even when this process ignores it`() {
        val ignored = withSignalIgnored(SIGXFSZ) { childSignals("SigIgn") }

        assertFalse(ignored.has(SIGXFSZ), "SigIgn ${ignored.toString(16)}")
    }

    @Test
    fun `a child gets SIGCHLD at its default even when this process ignores it`() {
        val ignored = withSignalIgnored(SIGCHLD) { childSignals("SigIgn") }

        assertFalse(ignored.has(SIGCHLD), "SigIgn ${ignored.toString(16)}")
    }

    // The system reaps the child itself, so the wait has no exit code to give.
    @Test
    fun `with SIGCHLD ignored in this process a child ends with WaitFailed NoChild instead of its exit code`() {
        val events = withSignalIgnored(SIGCHLD) { sh("exit 3").events() }

        assertTrue(events.none { it is ChildEvent.Exited }, "$events")
        val failed = assertIs<ExecError.WaitFailed>(events.filterIsInstance<ChildEvent.Failed>().single().error)
        assertEquals(SystemCause.NoChild to Errno.ECHILD.linuxNumber, failed.cause to failed.errno)
    }

    @Test
    fun `with SIGCHLD ignored output that ends inside a character still arrives before WaitFailed`() {
        val events = withSignalIgnored(SIGCHLD) { sh("printf 'caf\\303'").events() }

        assertEquals("caf\uFFFD", events.text(ChildStream.Stdout), "$events")
        assertIs<ChildEvent.Failed>(events.last(), "$events")
    }

    @Test
    fun `stop still reaches the job a child left in its group after the system reaped the child`() {
        var child: Child? = null
        try {
            val failed = withSignalIgnored(SIGCHLD) {
                val started = SystemStarter.start(sh("sleep 34 >/dev/null 2>&1 & exit 0")).assertSuccess()
                child = started
                generateSequence { started.next() }.firstOrNull { it is ChildEvent.Failed }
            }
            assertIs<ChildEvent.Failed>(failed)
            val group = assertNotNull(child).pid
            assertTrue(eventually(2.seconds) { sleepsIn(group).isNotEmpty() }, "the job did not start")

            assertEquals(Ok(Unit), child?.stop())
            assertTrue(eventually(2.seconds) { sleepsIn(group).isEmpty() }, "still running: ${sleepsIn(group)}")
        } finally {
            child?.let { killSleepsIn(it.pid) }
            child?.detach()
        }
    }
}
