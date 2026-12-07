package com.fromwau.kern.exec

import kotlinx.io.files.Path

/** How a start opens the child's end of one standard stream, every descriptor close-on-exec. */
internal sealed interface StreamPlan {
    /** What a start that could not carry out this plan fails with, for the system's [reason]. */
    fun failure(
        command: Command,
        reason: String,
    ): ExecError.StartError = ExecError.StartFailed(command.argv, reason)

    /** A pipe whose read end is the child's when [childReads], and does not block when [nonblockingRead]. */
    data class Pipe(
        val childReads: Boolean,
        val nonblockingRead: Boolean,
    ) : StreamPlan

    /** `/dev/null`, opened write-only when [write], else read-only. */
    data class DevNull(val write: Boolean) : StreamPlan

    /** A copy of [fd] numbered above the standard three, so the child's own setup cannot close it. */
    data class Dup(val fd: Int) : StreamPlan

    /**
     * The file at [path], opened write-only with no controlling terminal, created with [NEW_FILE_MODE] when missing,
     * appended to when [append] and emptied first when not; [requested] is the path the command gave for [stream].
     */
    data class File(
        val path: String,
        val append: Boolean,
        val requested: Path,
        val stream: ChildStream,
    ) : StreamPlan {
        override fun failure(
            command: Command,
            reason: String,
        ): ExecError.StartError = ExecError.OutputFileFailed(requested, stream, reason)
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

/**
 * How a start opens the child's end of [stream]; [childStdout] is the child's stdout end once opened, which stderr
 * copies when it goes to stdout.
 */
internal fun Command.outputPlan(
    stream: ChildStream,
    childStdout: Int,
): StreamPlan = when (val output = if (stream == ChildStream.Stdout) stdout else stderr) {
    Output.Pipe -> StreamPlan.Pipe(childReads = false, nonblockingRead = true)
    Output.Discard -> StreamPlan.DevNull(write = true)
    Output.Inherit -> StreamPlan.Dup(if (stream == ChildStream.Stdout) 1 else 2)
    Output.ToStdout -> StreamPlan.Dup(childStdout)
    is Output.File -> StreamPlan.File(fileOf(output), output.append, output.path, stream)
}
