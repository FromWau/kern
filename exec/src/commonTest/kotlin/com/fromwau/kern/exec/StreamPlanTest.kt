package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.test.support.linuxNumber
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamPlanTest {
    private val argv = listOf("tool").map(::OsString)

    @Test
    fun `bytes for stdin are a blocking pipe the child reads`() = assertEquals(
        StreamPlan.Pipe(childReads = true, nonblockingRead = false),
        Command(argv, stdin = Stdin.Bytes(byteArrayOf(1))).stdinPlan(),
    )

    @Test
    fun `an empty stdin is dev null read-only`() =
        assertEquals(StreamPlan.DevNull(write = false), Command(argv, stdin = Stdin.Empty).stdinPlan())

    @Test
    fun `a piped output is a pipe whose read end does not block`() {
        val command = Command(argv, stdout = Output.Pipe, stderr = Output.Pipe)
        val pipe = StreamPlan.Pipe(childReads = false, nonblockingRead = true)

        assertEquals(pipe, command.stdoutPlan())
        assertEquals(pipe, command.stderrPlan(childStdout = 7))
    }

    @Test
    fun `a discarded output is dev null write-only`() {
        val command = Command(argv, stdout = Output.Discard, stderr = Output.Discard)

        assertEquals(StreamPlan.DevNull(write = true), command.stdoutPlan())
        assertEquals(StreamPlan.DevNull(write = true), command.stderrPlan(childStdout = 7))
    }

    @Test
    fun `an inherited output copies the same-named stream of this process`() {
        val command = Command(argv, stdout = Output.Inherit, stderr = Output.Inherit)

        assertEquals(StreamPlan.Inherited(1), command.stdoutPlan())
        assertEquals(StreamPlan.Inherited(2), command.stderrPlan(childStdout = 7))
    }

    @Test
    fun `an inherited output this process has closed is dev null and no other failure is replaced`() {
        assertEquals(StreamPlan.DevNull(write = true), StreamPlan.Inherited(1).instead(Errno.EBADF.linuxNumber))
        assertEquals(null, StreamPlan.Inherited(1).instead(Errno.EMFILE.linuxNumber))
        assertEquals(null, StreamPlan.Dup(7).instead(Errno.EBADF.linuxNumber))
    }

    @Test
    fun `stderr to stdout copies the stdout end of the child`() = assertEquals(
        StreamPlan.Dup(7),
        Command(argv, stderr = Output.ToStdout).stderrPlan(childStdout = 7),
    )

    @Test
    fun `a file output is opened from the working folder and appended to only when asked`() {
        val command = Command(
            argv,
            workingDirectory = Path("/work"),
            stdout = Output.File(Path("out.log")),
            stderr = Output.File(Path("/var/err.log"), append = true),
        )

        assertEquals(
            StreamPlan.File(
                Path("/work/out.log"),
                append = false,
                requested = Path("out.log"),
                stream = ChildStream.Stdout,
            ),
            command.stdoutPlan(),
        )
        assertEquals(
            StreamPlan.File(
                Path("/var/err.log"),
                append = true,
                requested = Path("/var/err.log"),
                stream = ChildStream.Stderr,
            ),
            command.stderrPlan(childStdout = 7),
        )
    }

    @Test
    fun `a file that cannot be opened is OutputFileFailed naming the path the command gave`() {
        val command = Command(argv, stderr = Output.File(Path("err.log")))

        assertEquals(
            ExecError.OutputFileFailed(
                Path("err.log"),
                ChildStream.Stderr,
                SystemCause.Denied,
                Errno.EACCES.linuxNumber,
            ),
            command.stderrPlan(childStdout = 7).failure(command, Errno.EACCES.linuxNumber),
        )
    }

    @Test
    fun `every other plan that fails is StartFailed`() {
        val command = Command(argv, stdin = Stdin.Bytes(byteArrayOf(1)), stderr = Output.ToStdout)
        val plans = listOf(
            command.stdinPlan(),
            command.stdoutPlan(),
            command.stderrPlan(childStdout = 7),
            Command(argv).stdinPlan(),
            Command(argv, stdout = Output.Discard).stdoutPlan(),
            Command(argv, stdout = Output.Inherit).stdoutPlan(),
        )

        val tooMany = ExecError.StartFailed(argv, SystemCause.TooManyOpenFiles, Errno.EMFILE.linuxNumber)
        plans.forEach { assertEquals(tooMany, it.failure(command, Errno.EMFILE.linuxNumber)) }
    }
}
