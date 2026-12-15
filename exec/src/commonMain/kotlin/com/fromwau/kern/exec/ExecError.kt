package com.fromwau.kern.exec

import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.env.NameProblem
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.printed
import com.fromwau.kern.result.ResultError
import kotlin.time.Duration

/** Why a child could not be started, signalled or read. */
public sealed interface ExecError : ResultError {
    /** Why [Starter.start] started nothing; every other [ExecError] comes from a child that started. */
    public sealed interface StartError : ExecError

    /** The command's argv is empty. */
    public data object EmptyCommand : StartError

    /**
     * The command holds what no process can be given, such as a NUL character in an argument or an environment
     * variable name holding `=`. Nothing was started.
     *
     * @property argv the command's argv.
     * @property problem what is wrong with it.
     */
    public data class InvalidCommand(val argv: List<OsString>, val problem: CommandProblem) : StartError {
        override fun toString(): String = printed("InvalidCommand", "argv" to argv, "problem" to problem)
    }

    /**
     * No program of this name was found.
     *
     * @property program the name, as given in argv.
     */
    public data class ProgramNotFound(val program: OsString) : StartError {
        override fun toString(): String = printed("ProgramNotFound", "program" to program)
    }

    /**
     * The program exists but may not be run. For a bare name, nothing in `PATH` could be run, and a folder there could
     * not be searched or held something of that name this user may not run.
     *
     * @property program the name, as given in argv.
     */
    public data class NotExecutable(val program: OsString) : StartError {
        override fun toString(): String = printed("NotExecutable", "program" to program)
    }

    /**
     * The command's working directory does not exist or is not a folder.
     *
     * @property path the folder asked for.
     */
    public data class WorkingDirectoryMissing(val path: Path) : StartError {
        override fun toString(): String = printed("WorkingDirectoryMissing", "path" to path)
    }

    /**
     * The file [Output.File] names for [stream] could not be opened, so nothing was started.
     *
     * @property path the file, a relative one taken from the command's working folder.
     * @property stream the stream that was to go there.
     * @property cause what `open` said: [SystemCause.Denied], [SystemCause.NotFound] for a missing folder on the way,
     * [SystemCause.ReadOnly], [SystemCause.NoSpace], [SystemCause.Loop], [SystemCause.TooManyOpenFiles],
     * [SystemCause.NoResources], [SystemCause.ExecutableFileBusy], [SystemCause.Interrupted] or [SystemCause.Other],
     * as for a folder at that path.
     * @property errno the system's error number behind [cause].
     */
    public data class OutputFileFailed(
        val path: Path,
        val stream: ChildStream,
        val cause: SystemCause,
        val errno: Int?,
    ) : StartError {
        override fun toString(): String = printed(
            "OutputFileFailed",
            "path" to path,
            "stream" to stream,
            "cause" to cause,
            "errno" to errno,
        )
    }

    /**
     * The program exists and may be run, but what it needs to run is missing: the interpreter its `#!` line names, or
     * the dynamic loader a binary built for another system asks for.
     *
     * @property program the name, as given in argv.
     */
    public data class InterpreterMissing(val program: OsString) : StartError {
        override fun toString(): String = printed("InterpreterMissing", "program" to program)
    }

    /**
     * This platform cannot start children, on the JVM alone: which reason is the subcase. Native Linux never answers
     * it.
     */
    public sealed interface Unsupported : StartError {
        /**
         * The JVM itself cannot start children: it runs on a system other than Linux or a CPU other than x86_64, or
         * it denies this library native access, as [why] says.
         */
        public data class Platform(val why: NativeUnavailable) : Unsupported

        /**
         * kern's spawn helper would be kept in this user's cache folder, which [cause] says cannot be found: set
         * `HOME` or `XDG_CACHE_HOME`.
         */
        public data class CacheFolderUnknown(val cause: DirsError) : Unsupported

        /**
         * kern's spawn helper cannot be used, as [why] says.
         *
         * @property why which step refused it.
         * @property path the folder or file in the cache folder it concerns, or null for the jar, a memfd or the
         * helper's own answer.
         * @property cause what the system said, where it was asked and refused; else null.
         * @property errno the system's error number behind [cause], or null where it gave none.
         */
        public data class HelperUnusable(
            val why: HelperProblem,
            val path: Path?,
            val cause: SystemCause?,
            val errno: Int?,
        ) : Unsupported {
            override fun toString(): String = printed(
                "HelperUnusable",
                "why" to why,
                "path" to path,
                "cause" to cause,
                "errno" to errno,
            )
        }
    }

    /**
     * The operating system refused to start the child, such as when a process or memory limit was reached.
     *
     * @property argv the command's argv.
     * @property cause what the system said: [SystemCause.NoResources] at a limit on processes or threads or short of
     * memory, [SystemCause.TooManyOpenFiles], [SystemCause.Denied] for a working
     * folder this user may not enter, [SystemCause.ArgumentListTooLong], [SystemCause.ExecutableFileBusy],
     * [SystemCause.NotExecutable] for a file the system cannot run, such as a script with no `#!` line, which no shell
     * is asked to run instead, [SystemCause.Loop], also for a link loop in a folder of `PATH`,
     * [SystemCause.NameTooLong] for a bare program name longer than 255 bytes, [SystemCause.InputOutput],
     * [SystemCause.Interrupted] when a signal ended the start before the program ran, or [SystemCause.Other].
     * @property errno the system's error number behind [cause], or null where it gave none: for a thread the JVM
     * could not start, which is [SystemCause.NoResources], and for a start ended by a signal.
     */
    public data class StartFailed(val argv: List<OsString>, val cause: SystemCause, val errno: Int?) : StartError {
        override fun toString(): String = printed("StartFailed", "argv" to argv, "cause" to cause, "errno" to errno)
    }

    /**
     * Sending a signal failed.
     *
     * @property pid the child.
     * @property cause what `kill` said: [SystemCause.InvalidInput] for a signal number the system does not know,
     * [SystemCause.Denied] when the group holds a process this user may not signal, else [SystemCause.Other].
     * @property errno the system's error number behind [cause].
     */
    public data class StopFailed(val pid: Int, val cause: SystemCause, val errno: Int?) : ExecError

    /**
     * Reading a stream of the child failed. A pipe kern made fails to read only through a bug, so [cause] is mostly
     * [SystemCause.BadDescriptor], [SystemCause.InvalidInput] or [SystemCause.Other].
     *
     * @property stream the stream.
     * @property cause what `read` said.
     * @property errno the system's error number behind [cause].
     */
    public data class ReadFailed(val stream: ChildStream, val cause: SystemCause, val errno: Int?) : ExecError

    /**
     * Waiting for the child to end failed.
     *
     * @property pid the child.
     * @property cause what the system said: [SystemCause.NoChild] when this process ignores SIGCHLD or something else
     * in it reaped the child, [SystemCause.NoResources] when `poll` was short of memory, else [SystemCause.Other].
     * @property errno the system's error number behind [cause].
     */
    public data class WaitFailed(val pid: Int, val cause: SystemCause, val errno: Int?) : ExecError

    /**
     * Writing the command's stdin failed for a reason other than the child closing it.
     *
     * @property cause [SystemCause.WriteZero] for a write that took none of the bytes left, else what `write` said,
     * which on a pipe kern made happens only through a bug.
     * @property errno the system's error number behind [cause], or null for [SystemCause.WriteZero].
     */
    public data class StdinFailed(val cause: SystemCause, val errno: Int?) : ExecError

    /**
     * What `run` from `kern:exec-coroutines` answers when the command was still running at its timeout. The command and
     * its process group were stopped.
     *
     * @property after the timeout.
     * @property stdout what it wrote to stdout before the timeout.
     * @property stderr what it wrote to stderr before the timeout.
     */
    public data class TimedOut(val after: Duration, val stdout: String, val stderr: String) : ExecError

    /**
     * What `awaitExit` from `kern:exec-coroutines` returns when no exit is left to read: the child was detached with
     * [Child.detach], or its events were read to the end.
     */
    public data object Detached : ExecError
}

/** What in a command no process can be given: a C string ends at its first NUL, and an environment entry at its `=`. */
public sealed interface CommandProblem {
    /** The argument at [index] in argv holds a NUL character. */
    public data class ArgumentHoldsNul(val index: Int) : CommandProblem

    /** The environment variable [name] the command sets cannot name a variable, as [why] says. */
    public data class BadEnvironmentName(val name: String, val why: NameProblem) : CommandProblem

    /** The value the command gives the environment variable [name] holds a NUL character. */
    public data class EnvironmentValueHoldsNul(val name: String) : CommandProblem

    /** The working directory holds a NUL character. */
    public data object WorkingDirectoryHoldsNul : CommandProblem

    /** The file [Output.File] names for [stream] holds a NUL character. */
    public data class OutputFileHoldsNul(val stream: ChildStream) : CommandProblem
}

/** Why kern's spawn helper cannot be used on this JVM. */
public enum class HelperProblem {
    /** The jar holds no helper for x86_64 Linux, as when it was repackaged without its resources. */
    MissingFromJar,

    /**
     * The folder it would be kept in, the cache folder or its kern or kern/exec folder below, is not this user's
     * alone: another user owns it, or its group or everyone else may change or read it, as `chmod 700` fixes.
     */
    FolderUntrusted,

    /** It could not be written to, or opened from, the cache folder. */
    NotStored,

    /** The file at its name holds something other than this kern's helper. */
    ForeignContent,

    /** The system will not run it, as from a folder on a `noexec` mount. */
    NotRunnable,

    /** It ran but refused the start, or answered what kern cannot read: a helper of another kern version, or a bug. */
    Refused,
}
