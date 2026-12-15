package com.fromwau.kern.exec

import com.fromwau.kern.env.nameProblemOf
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.toCBytesOrNull
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap

private const val NUL: Byte = 0

/** What in this command no process can be given, as an [ExecError.InvalidCommand] says, or null when nothing. */
internal fun Command.problem(): CommandProblem? {
    argv.forEachIndexed { index, argument ->
        if (argument.holdsNul()) return CommandProblem.ArgumentHoldsNul(index)
    }
    val variables = when (val environment = environment) {
        Environment.Inherit -> emptyMap()
        is Environment.InheritWith -> environment.set
        is Environment.Exactly -> environment.variables
    }
    for ((name, value) in variables) {
        nameProblemOf(name)?.let { return CommandProblem.BadEnvironmentName(name, it) }
        if (value.holdsNul()) return CommandProblem.EnvironmentValueHoldsNul(name)
    }
    if (workingDirectory?.let { it.toCBytesOrNull() == null } == true) return CommandProblem.WorkingDirectoryHoldsNul
    for ((stream, output) in listOf(ChildStream.Stdout to stdout, ChildStream.Stderr to stderr)) {
        val holdsNul = output is Output.File && output.path.toCBytesOrNull() == null
        if (holdsNul) return CommandProblem.OutputFileHoldsNul(stream)
    }
    return null
}

private fun OsString.holdsNul(): Boolean = NUL in encodedBytes()

/** `0666`, which the umask narrows: the mode a shell's `>` creates an output file with. */
internal const val NEW_FILE_MODE: Int = 0b110_110_110

/** The file [output] names, as this process opens it: a relative one from the child's working folder. */
internal fun Command.fileOf(output: Output.File): Path = workingDirectory?.let { it / output.path } ?: output.path

/**
 * Checks [command] the way every [SystemStarter] does before starting it: not empty, nothing [problem] finds,
 * no [unsupported] case, then its environment made from [inherited] and its program looked up on that `PATH`. Hands
 * [start] the name the command gives, the path it was found at, and the environment as `NAME=value` entries.
 */
internal fun startChecked(
    command: Command,
    inherited: () -> List<ByteArray>,
    unsupported: () -> ExecError.Unsupported?,
    start: (name: OsString, program: Path, environment: List<ByteArray>) -> Result<Child, ExecError.StartError>,
): Result<Child, ExecError.StartError> {
    val name = command.argv.firstOrNull() ?: return Err(ExecError.EmptyCommand)
    command.problem()?.let { return Err(ExecError.InvalidCommand(command.argv, it)) }
    unsupported()?.let { return Err(it) }
    val environment = childEnvironment(command.environment, inherited)
    val path = environment.valueOf("PATH")?.let { OsString.fromSystemBytes(it) }
    return command.lookUp(name, path).flatMap { program ->
        start(name, program, environmentEntries(environment))
    }
}
