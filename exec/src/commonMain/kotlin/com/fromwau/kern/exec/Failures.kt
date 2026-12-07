package com.fromwau.kern.exec

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

/**
 * The few errno values exec decides on, by their numbers on x86_64 Linux, the only system exec starts children on,
 * natively or on the JVM. Not every errno: any other is a failure exec reports with its message, so [fromOrNull]
 * answers null for it.
 */
internal enum class Errno(val number: Int) {
    EPERM(1),
    ENOENT(2),
    ESRCH(3),
    EINTR(4),
    ENOEXEC(8),
    EAGAIN(11),
    EACCES(13),
    ENOTDIR(20),
    EINVAL(22),
    EPIPE(32),
    ECONNRESET(104),
    ;

    companion object {
        /** The value with [number], or null for one exec does not decide on. */
        fun fromOrNull(number: Int): Errno? = entries.firstOrNull { it.number == number }
    }
}

/** What a write of the child's input answers when a call took none of the bytes left; asked again, it would forever. */
internal const val WROTE_NONE = "a write took none of the bytes left"

/** Which step of a start failed, as far as the start can tell. */
internal enum class StartStep {
    /** Changing to the command's working directory. */
    WorkingDirectory,

    /** Running the program. */
    Program,
}

/** The step a start reported as [reported], where [directory] and [program] number those two; null for any other. */
internal fun startStepOf(
    reported: Int,
    directory: Int,
    program: Int,
): StartStep? = when (reported) {
    directory -> StartStep.WorkingDirectory
    program -> StartStep.Program
    else -> null
}

/**
 * The error a start that failed at [step], null for any other step, with [errno] answers: the one table both of exec's
 * Linux back-ends use, so the same failure is the same error whichever one ran. [name] is the program as the command
 * names it, [program] the path it was found at.
 */
internal fun Command.startFailure(
    step: StartStep?,
    errno: Int,
    name: String,
    program: String,
    reason: (Int) -> String,
): ExecError.StartError {
    val folder = workingDirectory
    val known = Errno.fromOrNull(errno)
    return when {
        step == StartStep.WorkingDirectory && (known == Errno.ENOENT || known == Errno.ENOTDIR) && folder != null ->
            ExecError.WorkingDirectoryMissing(folder)
        step == StartStep.Program && known == Errno.ENOENT -> programMissing(this, name, program)
        step == StartStep.Program && known == Errno.EACCES -> ExecError.NotExecutable(name)
        else -> ExecError.StartFailed(argv, reason(errno))
    }
}

/** What a read of the child's output that failed with an errno means. */
internal enum class ReadFailure {
    /** A signal came first: read again. */
    Interrupted,

    /** The pipe holds nothing yet: wait for the next poll. */
    NothingYet,

    /** The read failed: report it. */
    Failed,
}

/** [ReadFailure] for [errno]. */
internal fun readFailureOf(errno: Int): ReadFailure = when (Errno.fromOrNull(errno)) {
    Errno.EINTR -> ReadFailure.Interrupted
    Errno.EAGAIN -> ReadFailure.NothingYet
    else -> ReadFailure.Failed
}

/** What a `kill` of the child's group that answered [errno], 0 for none, means: a group already gone was stopped. */
internal fun stopResult(
    pid: Int,
    errno: Int,
    reason: (Int) -> String,
): EmptyResult<ExecError> = if (errno == 0 || Errno.fromOrNull(errno) == Errno.ESRCH) {
    Ok(Unit)
} else {
    Err(ExecError.StopFailed(pid, reason(errno)))
}
