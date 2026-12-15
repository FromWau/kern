package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

/** Which step of a start failed, as far as the start can tell, by the [number] kern_exec_child.h reports it with. */
internal enum class StartStep(val number: Int) {
    /** Changing to the command's working directory. */
    WorkingDirectory(2),

    /** Running the program. */
    Program(3),
    ;

    companion object {
        /** The step a start reported as [number]; null for any other. */
        fun fromOrNull(number: Int): StartStep? = entries.firstOrNull { it.number == number }
    }
}

/**
 * The error a start that failed at [step], null for any other step, with [errno] answers: the one table both of exec's
 * Linux back-ends use, so the same failure is the same error whichever one ran. [name] is the program as the command
 * names it, [program] the path it was found at.
 */
internal fun Command.startFailure(
    step: StartStep?,
    errno: Int,
    name: OsString,
    program: Path,
): ExecError.StartError {
    val folder = workingDirectory
    val known = Errno.fromLinuxOrNull(errno)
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
internal fun readFailureOf(errno: Int): ReadFailure = when (Errno.fromLinuxOrNull(errno)) {
    Errno.EINTR -> ReadFailure.Interrupted
    Errno.EAGAIN -> ReadFailure.NothingYet
    else -> ReadFailure.Failed
}

/** What a `kill` of the child's group that answered [errno], 0 for none, means: a group already gone was stopped. */
internal fun stopResult(
    pid: Int,
    errno: Int,
): EmptyResult<ExecError> = if (errno == 0 || Errno.fromLinuxOrNull(errno) == Errno.ESRCH) {
    Ok(Unit)
} else {
    Err(ExecError.StopFailed(pid, SystemCause.ofStartErrno(errno), errno))
}

/** The [ExecError.StartFailed] of this command for a call that failed with [errno]. */
internal fun Command.startFailed(errno: Int): ExecError.StartFailed =
    ExecError.StartFailed(argv, SystemCause.ofStartErrno(errno), errno)

/** The [ExecError.StdinFailed] a write that took none of the bytes left answers: asked again, it would forever. */
internal val WROTE_NONE = ExecError.StdinFailed(SystemCause.WriteZero, errno = null)
