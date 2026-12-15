package com.fromwau.kern.exec

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.test.support.javaCommand
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout.JAVA_INT
import kotlin.test.Test
import kotlin.test.assertEquals

class ClosedStandardStreamJvmTest {
    @Test
    fun `child ends on the numbers of the standard streams still reach the streams they are for`() {
        val events = Command(javaCommand(StartWithEndsOnStandardNumbers::class)).events()

        assertEquals("out\n", events.text(ChildStream.Stdout), events.text(ChildStream.Stderr))
    }
}

/**
 * Starts `echo out` with its stdout end, this JVM's own stdout, on fd 0 and its stdin end, `/dev/null`, on fd 1: where
 * a process with its standard streams closed has the ends a start opens. Prints on stderr what the start answered.
 */
object StartWithEndsOnStandardNumbers {
    private val dup3 = libcHandle("dup3", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT))

    @JvmStatic
    fun main(args: Array<String>) = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val stdout = Libc.duplicate(state, 1, 3L)
        val nothing = Libc.open.invokeWithArguments(
            state,
            arena.allocateFrom("/dev/null"),
            OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit,
            0,
        ) as Int
        check(dup3.invokeWithArguments(stdout, 0, OpenFlag.CLOEXEC.bit) as Int == 0)
        check(dup3.invokeWithArguments(nothing, 1, OpenFlag.CLOEXEC.bit) as Int == 1)
        closeFd(stdout)
        closeFd(nothing)
        val fds = StartFds(FfmStarter.startCalls())
        fds.stdinChild = 1
        fds.stdoutChild = 0
        fds.stderrChild = Libc.duplicate(state, 2, 3L)
        val echo = Command(listOf("/bin/sh", "-c", "echo out"))
        System.err.println(FfmStarter.spawn(echo, OsString("/bin/sh"), Path("/bin/sh"), emptyList(), fds))
        fds.closeChildEnds()
    }
}
