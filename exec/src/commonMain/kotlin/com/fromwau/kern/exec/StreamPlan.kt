package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

/** How a start opens the child's end of one standard stream, every descriptor close-on-exec. */
internal sealed interface StreamPlan {
    /** What a start that could not carry out this plan fails with, for the system's [errno]. */
    fun failure(
        command: Command,
        errno: Int,
    ): ExecError.StartError = command.startFailed(errno)

    /** The plan to carry out instead when this one failed with [errno], or null to fail the start. */
    fun instead(errno: Int): StreamPlan? = null

    /** A pipe whose read end is the child's when [childReads], and does not block when [nonblockingRead]. */
    data class Pipe(
        val childReads: Boolean,
        val nonblockingRead: Boolean,
    ) : StreamPlan

    /** `/dev/null`, opened write-only when [write], else read-only. */
    data class DevNull(val write: Boolean) : StreamPlan

    /** A copy of [fd] numbered above the standard three, so the child's own setup cannot close it. */
    data class Dup(val fd: Int) : StreamPlan

    /** A [Dup] of this process's own [fd], or `/dev/null` for the child when this process has it closed. */
    data class Inherited(val fd: Int) : StreamPlan {
        override fun instead(errno: Int): StreamPlan? =
            if (errno == Errno.EBADF.valueHere()) DevNull(write = true) else null
    }

    /**
     * The file at [path], opened write-only with no controlling terminal, created with [NEW_FILE_MODE] when missing,
     * appended to when [append] and emptied first when not; [requested] is the path the command gave for [stream].
     */
    data class File(
        val path: Path,
        val append: Boolean,
        val requested: Path,
        val stream: ChildStream,
    ) : StreamPlan {
        override fun failure(
            command: Command,
            errno: Int,
        ): ExecError.StartError = ExecError.OutputFileFailed(requested, stream, SystemCause.ofErrno(errno), errno)
    }
}

/** The child's end of a stream, and this process's end of it when piped, else -1. */
internal class StreamEnds(
    val child: Int,
    val parent: Int = -1,
)

/** How a start opens the child's standard input. */
internal fun Command.stdinPlan(): StreamPlan = when (stdin) {
    is Stdin.Bytes -> StreamPlan.Pipe(childReads = true, nonblockingRead = false)
    Stdin.Empty -> StreamPlan.DevNull(write = false)
}

/** How a start opens the child's stdout. */
internal fun Command.stdoutPlan(): StreamPlan = when (val output = stdout) {
    Output.Pipe -> StreamPlan.Pipe(childReads = false, nonblockingRead = true)
    Output.Discard -> StreamPlan.DevNull(write = true)
    Output.Inherit -> StreamPlan.Inherited(1)
    is Output.File -> StreamPlan.File(fileOf(output), output.append, output.path, ChildStream.Stdout)
}

/** How a start opens the child's stderr; [childStdout] is the child's stdout end, which stderr copies to stdout. */
internal fun Command.stderrPlan(childStdout: Int): StreamPlan = when (val output = stderr) {
    Output.Pipe -> StreamPlan.Pipe(childReads = false, nonblockingRead = true)
    Output.Discard -> StreamPlan.DevNull(write = true)
    Output.Inherit -> StreamPlan.Inherited(2)
    Output.ToStdout -> StreamPlan.Dup(childStdout)
    is Output.File -> StreamPlan.File(fileOf(output), output.append, output.path, ChildStream.Stderr)
}

/** The child's three standard streams. */
internal enum class StandardStream { Stdin, Stdout, Stderr }

/**
 * Opens the child's end of each standard stream by [carryOut], handing each to [keep] as it opens, and returns null or
 * why the start fails. An inherited stream opens first, so a descriptor this start opens cannot take the number of
 * one this process has closed before it is looked at.
 */
internal fun Command.openStreams(
    carryOut: (StreamPlan) -> Result<StreamEnds, ExecError.StartError>,
    keep: (StandardStream, StreamEnds) -> Unit,
): ExecError.StartError? {
    val inherited = listOfNotNull(
        StandardStream.Stdout.takeIf { stdout == Output.Inherit },
        StandardStream.Stderr.takeIf { stderr == Output.Inherit },
    )
    var stdoutChild = -1
    for (stream in inherited + (StandardStream.entries - inherited)) {
        val plan = when (stream) {
            StandardStream.Stdin -> stdinPlan()
            StandardStream.Stdout -> stdoutPlan()
            StandardStream.Stderr -> stderrPlan(stdoutChild)
        }
        when (val opened = carryOut(plan)) {
            is Ok -> {
                if (stream == StandardStream.Stdout) stdoutChild = opened.value.child
                keep(stream, opened.value)
            }
            is Err -> return opened.error
        }
    }
    return null
}
