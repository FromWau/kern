package com.fromwau.kern.exec

import com.fromwau.kern.env.NameProblem
import com.fromwau.kern.env.nameProblemOf
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.text.decodeUtf8

private const val NUL = '\u0000'

/**
 * What in this command no process can be given, as the problem of an [ExecError.InvalidCommand], or null when nothing.
 * A C string ends at its first NUL, and an environment entry is split at its first `=`.
 */
internal fun Command.unstartableReason(): String? {
    argv.forEachIndexed { index, argument ->
        if (NUL in argument) return "argument $index holds a NUL character"
    }
    val variables = when (val environment = environment) {
        Environment.Inherit -> emptyMap()
        is Environment.InheritWith -> environment.set
        is Environment.Exactly -> environment.variables
    }
    for ((name, value) in variables) {
        when (nameProblemOf(name)) {
            NameProblem.Empty -> return "an environment variable name is empty"
            NameProblem.HoldsEquals -> return "environment variable name \"$name\" holds '='"
            NameProblem.HoldsNul -> return "an environment variable name holds a NUL character"
            NameProblem.UnpairedSurrogate -> return "an environment variable name holds an unpaired surrogate"
            null -> if (NUL in value) return "environment variable $name holds a NUL character"
        }
    }
    if (workingDirectory?.toString()?.contains(NUL) == true) return "the working directory holds a NUL character"
    if (stdout == Output.ToStdout) return "stdout cannot go to stdout"
    for ((name, output) in listOf("stdout" to stdout, "stderr" to stderr)) {
        if (output is Output.File && NUL in output.path.toString()) return "the $name file holds a NUL character"
    }
    return null
}

/** `0666`, which the umask narrows: the mode a shell's `>` creates an output file with. */
internal const val NEW_FILE_MODE: Int = 0b110_110_110

/** The file [output] names, as this process opens it: a relative one from the child's working folder. */
internal fun Command.fileOf(output: Output.File): String =
    fromWorkingDirectory(output.path.toString(), workingDirectory).toString()

/**
 * Checks [command] the way every [SystemStarter] does before starting it: not empty, nothing [unstartableReason] finds,
 * no [unsupported] reason, then its environment made from [inherited] and its program looked up on that `PATH`. Hands
 * [start] the name the command gives, the path it was found at, and the environment as `NAME=value` entries.
 */
internal fun startChecked(
    command: Command,
    inherited: () -> List<ByteArray>,
    unsupported: () -> String? = { null },
    start: (name: String, program: String, environment: List<ByteArray>) -> Result<Child, ExecError.StartError>,
): Result<Child, ExecError.StartError> {
    val name = command.argv.firstOrNull() ?: return Err(ExecError.EmptyCommand)
    command.unstartableReason()?.let { return Err(ExecError.InvalidCommand(command.argv, it)) }
    unsupported()?.let { return Err(ExecError.Unsupported(it)) }
    val environment = childEnvironment(command.environment, inherited)
    return lookUp(name, environment.valueOf("PATH")?.decodeUtf8(), command.workingDirectory).flatMap { program ->
        start(name, program, environmentEntries(environment))
    }
}
