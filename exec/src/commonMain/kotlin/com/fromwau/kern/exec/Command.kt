package com.fromwau.kern.exec

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

/**
 * A program to start and how to start it, as Rust's `std::process::Command` takes it: the program, its arguments and
 * the values of its environment as [OsString]s, so a word that is not valid text reaches the child as its bytes.
 *
 * ```kotlin
 * val command = Command(
 *     argv = listOf("git", "log", "--oneline"),
 *     workingDirectory = Path("/work/repo"),
 * )
 * ```
 *
 * @property argv the program followed by its arguments, passed to it exactly as given: no shell reads them, so
 * spaces, quotes, empty strings and `*` mean nothing special. A name without a `/` is looked up in the `PATH` of
 * the child's [environment], folder names kept as the system holds them. An empty list starts nothing and is
 * [ExecError.EmptyCommand]; an argument holding a NUL is [ExecError.InvalidCommand].
 * @property environment the variables the child sees. A name that is empty or holds `=`, or a name or value holding a
 * NUL, is [ExecError.InvalidCommand].
 * @property workingDirectory the folder the child starts in, or this process's own when null. A path holding a NUL
 * character is [ExecError.InvalidCommand].
 * @property stdin what the child reads from its standard input.
 * @property stdout where the child's standard output goes; read through [Child.next] only when it is [Output.Pipe].
 * @property stderr where the child's standard error goes, as for [stdout], or [Output.ToStdout] for wherever stdout
 * goes.
 * @property newSession whether the child leads a new session of its own, with no controlling terminal, instead of
 * joining this process's: then the hangup sent when this process's terminal closes never reaches it. Either way the
 * child runs in a process group of its own, which [Child.stop] signals.
 */
public data class Command(
    val argv: List<OsString>,
    val environment: Environment = Environment.Inherit,
    val workingDirectory: Path? = null,
    val stdin: Stdin = Stdin.Empty,
    val stdout: Output = Output.Pipe,
    val stderr: ErrorOutput = Output.Pipe,
    val newSession: Boolean = false,
) {
    public companion object {
        /** A [Command] whose [argv] is text, each word the [OsString] it spells. */
        public operator fun invoke(
            argv: List<String>,
            environment: Environment = Environment.Inherit,
            workingDirectory: Path? = null,
            stdin: Stdin = Stdin.Empty,
            stdout: Output = Output.Pipe,
            stderr: ErrorOutput = Output.Pipe,
            newSession: Boolean = false,
        ): Command = Command(argv.map(::OsString), environment, workingDirectory, stdin, stdout, stderr, newSession)
    }
}

/** The variables a child starts with. */
public sealed interface Environment {
    /**
     * This process's own variables, unchanged: byte for byte, a value that is not UTF-8 too, and an entry with no `=`
     * or an empty name as it is. For a name set twice, the first counts.
     */
    public data object Inherit : Environment

    /**
     * This process's variables with [set] added or replaced and then [unset] removed. An inherited entry with no `=` or
     * an empty name is passed on as it is: no name matches it.
     *
     * @property set variables to add, replacing a variable of the same name.
     * @property unset names of variables to remove; a name in both [set] and [unset] is removed.
     */
    public data class InheritWith(
        val set: Map<String, OsString>,
        val unset: Set<String> = emptySet(),
    ) : Environment {
        public companion object {
            /** [InheritWith] setting values that are text, each the [OsString] it spells. */
            public operator fun invoke(
                set: Map<String, String>,
                unset: Set<String> = emptySet(),
            ): InheritWith = InheritWith(set.asOsStrings(), unset)
        }
    }

    /**
     * Only [variables]: nothing is inherited, `PATH` included, so a bare program name is
     * [ExecError.ProgramNotFound] unless [variables] holds a `PATH` that finds it.
     */
    public data class Exactly(val variables: Map<String, OsString>) : Environment {
        public companion object {
            /** [Exactly] these variables, whose values are text, each the [OsString] it spells. */
            public operator fun invoke(variables: Map<String, String>): Exactly = Exactly(variables.asOsStrings())
        }
    }
}

private fun Map<String, String>.asOsStrings(): Map<String, OsString> = mapValues { OsString(it.value) }

/** What a child reads from its standard input. */
public sealed interface Stdin {
    /** Nothing: the child sees the end of its input at once. */
    public data object Empty : Stdin

    /**
     * Exactly [bytes], then the end of input. A child that exits without reading them all is not an error.
     *
     * @property bytes the content to write; not copied, so leave it unchanged until the child has exited.
     */
    public class Bytes(public val bytes: ByteArray) : Stdin
}

/** Where a child's standard error goes: any [Output], or [Output.ToStdout] for wherever stdout goes. */
public sealed interface ErrorOutput

/**
 * Where an output stream of a child goes. Only [Pipe] is read through [Child.next]; with neither stream piped,
 * [ChildEvent.OutputClosed] comes at once and [ChildEvent.Exited] when the child ends.
 */
public sealed interface Output : ErrorOutput {
    /** To this process, which reads it through [Child.next]. */
    public data object Pipe : Output

    /** Nowhere: the child writes to `/dev/null`, so a child that outlives this process never dies of SIGPIPE. */
    public data object Discard : Output

    /**
     * Wherever this process's own stream of that name goes, such as its terminal, or `/dev/null` when this process
     * has that stream closed.
     */
    public data object Inherit : Output

    /**
     * Into the file at [path], created when missing, with the mode a shell's `>` gives it.
     *
     * @property path the file; a relative one is taken from the command's working folder, as a shell's
     * `cd dir && cmd > log` does.
     * @property append whether to add to the end of an existing file instead of emptying it first.
     */
    public data class File(val path: Path, val append: Boolean = false) : Output

    /** For stderr only: wherever stdout goes, as a shell's `2>&1`. Not an [Output], so stdout cannot take it. */
    public data object ToStdout : ErrorOutput
}
