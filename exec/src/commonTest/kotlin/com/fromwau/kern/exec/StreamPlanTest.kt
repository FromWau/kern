package com.fromwau.kern.exec

import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamPlanTest {
    private val argv = listOf("tool")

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

        assertEquals(pipe, command.outputPlan(ChildStream.Stdout, childStdout = -1))
        assertEquals(pipe, command.outputPlan(ChildStream.Stderr, childStdout = 7))
    }

    @Test
    fun `a discarded output is dev null write-only`() {
        val command = Command(argv, stdout = Output.Discard, stderr = Output.Discard)

        assertEquals(StreamPlan.DevNull(write = true), command.outputPlan(ChildStream.Stdout, childStdout = -1))
        assertEquals(StreamPlan.DevNull(write = true), command.outputPlan(ChildStream.Stderr, childStdout = 7))
    }

    @Test
    fun `an inherited output copies the same-named stream of this process`() {
        val command = Command(argv, stdout = Output.Inherit, stderr = Output.Inherit)

        assertEquals(StreamPlan.Dup(1), command.outputPlan(ChildStream.Stdout, childStdout = -1))
        assertEquals(StreamPlan.Dup(2), command.outputPlan(ChildStream.Stderr, childStdout = 7))
    }

    @Test
    fun `stderr to stdout copies the stdout end of the child`() = assertEquals(
        StreamPlan.Dup(7),
        Command(argv, stderr = Output.ToStdout).outputPlan(ChildStream.Stderr, childStdout = 7),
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
            StreamPlan.File("/work/out.log", append = false, requested = Path("out.log"), stream = ChildStream.Stdout),
            command.outputPlan(ChildStream.Stdout, childStdout = -1),
        )
        assertEquals(
            StreamPlan.File(
                "/var/err.log",
                append = true,
                requested = Path("/var/err.log"),
                stream = ChildStream.Stderr,
            ),
            command.outputPlan(ChildStream.Stderr, childStdout = 7),
        )
    }

    @Test
    fun `a file that cannot be opened is OutputFileFailed naming the path the command gave`() {
        val command = Command(argv, stderr = Output.File(Path("err.log")))

        assertEquals(
            ExecError.OutputFileFailed(Path("err.log"), ChildStream.Stderr, "denied"),
            command.outputPlan(ChildStream.Stderr, childStdout = 7).failure(command, "denied"),
        )
    }

    @Test
    fun `every other plan that fails is StartFailed`() {
        val command = Command(argv, stdin = Stdin.Bytes(byteArrayOf(1)), stderr = Output.ToStdout)
        val plans = listOf(
            command.stdinPlan(),
            command.outputPlan(ChildStream.Stdout, childStdout = -1),
            command.outputPlan(ChildStream.Stderr, childStdout = 7),
            Command(argv).stdinPlan(),
            Command(argv, stdout = Output.Discard).outputPlan(ChildStream.Stdout, childStdout = -1),
            Command(argv, stdout = Output.Inherit).outputPlan(ChildStream.Stdout, childStdout = -1),
        )

        plans.forEach { assertEquals(ExecError.StartFailed(argv, "no fds"), it.failure(command, "no fds")) }
    }
}
