package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

/** The [Errno] numbered [number] on Linux, the only system exec starts children on, or null for one it lacks. */
internal fun errnoOrNull(number: Int): Errno? = Errno.entries.firstOrNull { it.linux == number }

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
): ExecError.StartError {
    val folder = workingDirectory
    val known = errnoOrNull(errno)
    return when {
        step == StartStep.WorkingDirectory && (known == Errno.ENOENT || known == Errno.ENOTDIR) && folder != null ->
            ExecError.WorkingDirectoryMissing(folder)
        step == StartStep.Program && known == Errno.ENOENT -> programMissing(this, name, program)
        step == StartStep.Program && known == Errno.EACCES -> ExecError.NotExecutable(name)
        else -> startFailed(errno)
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
internal fun readFailureOf(errno: Int): ReadFailure = when (errnoOrNull(errno)) {
    Errno.EINTR -> ReadFailure.Interrupted
    Errno.EAGAIN -> ReadFailure.NothingYet
    else -> ReadFailure.Failed
}

/** What a `kill` of the child's group that answered [errno], 0 for none, means: a group already gone was stopped. */
internal fun stopResult(
    pid: Int,
    errno: Int,
): EmptyResult<ExecError> = if (errno == 0 || errnoOrNull(errno) == Errno.ESRCH) {
    Ok(Unit)
} else {
    Err(ExecError.StopFailed(pid, SystemCause.ofStartErrno(errno), errno))
}

/** The [ExecError.StartFailed] of this command for a call that failed with [errno]. */
internal fun Command.startFailed(errno: Int): ExecError.StartFailed =
    ExecError.StartFailed(argv, SystemCause.ofStartErrno(errno), errno)

/** The [ExecError.StdinFailed] a write that took none of the bytes left answers: asked again, it would forever. */
internal val WROTE_NONE = ExecError.StdinFailed(SystemCause.WriteZero, errno = null)
