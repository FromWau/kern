package com.fromwau.kern.exec

import com.fromwau.kern.env.splitPaths
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

/** Linux's `NAME_MAX`: the most bytes one file name may hold. */
private const val NAME_MAX = 255

/** What a candidate for a program is. */
internal sealed interface ProgramFile {
    /** Nothing is there: the search goes on. */
    data object Missing : ProgramFile

    /**
     * Something is there that this process may not run, or a folder on the way may not be searched: the search goes
     * on, and ends in [ExecError.NotExecutable] when nothing later is found.
     */
    data object NotExecutable : ProgramFile

    /** A regular file this process may execute. */
    data object Executable : ProgramFile

    /** Looking it up failed with [errno], which ends the search. */
    data class Unreachable(val errno: Int) : ProgramFile
}

/**
 * The errors of looking up a candidate that the search passes over, by their Linux numbers: those glibc's `execvp`
 * passes over. `ENAMETOOLONG` here is a folder of `PATH` too long, as the program's own name is checked first.
 */
private enum class PassedOver(val linux: Int) {
    ENOENT(2),
    ENODEV(19),
    ENOTDIR(20),
    ENAMETOOLONG(36),
    ETIMEDOUT(110),
    ESTALE(116),
}

/** What the candidate at [path] is, looked up with the effective user and group, as starting it would be. */
internal expect fun programFile(path: Path): ProgramFile

/**
 * The [ProgramFile] for a candidate whose look-up answered [errno], 0 when it found something; [isRegularFile] and
 * [mayExecute] are asked only then.
 */
internal fun programFileOf(
    errno: Int,
    isRegularFile: () -> Boolean,
    mayExecute: () -> Boolean,
): ProgramFile = when {
    errno == Errno.EACCES.valueHere() -> ProgramFile.NotExecutable
    PassedOver.entries.any { it.linux == errno } -> ProgramFile.Missing
    errno != 0 -> ProgramFile.Unreachable(errno)
    !isRegularFile() || !mayExecute() -> ProgramFile.NotExecutable
    else -> ProgramFile.Executable
}

/**
 * The path to start [program] by, from the child's working folder. A name with a `/` is used as given. A bare name is
 * looked up in the folders of [path], the child's `PATH`, as `execvp` does: an empty entry is the working folder, and
 * relative ones are taken from it. Without a `PATH` it is not found, where glibc's `execvp` would search
 * `/bin:/usr/bin`. Folder names keep the bytes of [path], so one that is not valid text is still searched.
 */
internal fun Command.lookUp(program: OsString, path: OsString?): Result<Path, ExecError.StartError> {
    val units = program.encodedBytes()
    if (SLASH in units) return Ok(Path(program))
    if (units.size > NAME_MAX) return Err(startFailed(PassedOver.ENAMETOOLONG.linux))
    if (path == null) return Err(ExecError.ProgramNotFound(program))
    var seenNotExecutable = false
    for (folder in splitPaths(path)) {
        // An empty folder gives the bare name, which execve, unlike execvp, takes from the working folder.
        val candidate = folder / program
        when (val found = programFile(fromWorkingDirectory(candidate, workingDirectory))) {
            ProgramFile.Executable -> return Ok(candidate)
            ProgramFile.NotExecutable -> seenNotExecutable = true
            ProgramFile.Missing -> {}
            is ProgramFile.Unreachable -> return Err(startFailed(found.errno))
        }
    }
    return Err(if (seenNotExecutable) ExecError.NotExecutable(program) else ExecError.ProgramNotFound(program))
}

private const val SLASH = '/'.code.toByte()

/** [candidate] as the child sees it from [workingDirectory]: a relative path is taken from there. */
internal fun fromWorkingDirectory(candidate: Path, workingDirectory: Path?): Path =
    if (workingDirectory == null || candidate.hasRoot) candidate else workingDirectory / candidate

/**
 * What "no such file" from starting [program], the path [lookUp] gave for [name], means: the program is gone, or, when
 * it is there and may be run, what it needs to run is.
 */
internal fun programMissing(command: Command, name: OsString, program: Path): ExecError.StartError =
    if (programFile(fromWorkingDirectory(program, command.workingDirectory)) == ProgramFile.Executable) {
        ExecError.InterpreterMissing(name)
    } else {
        ExecError.ProgramNotFound(name)
    }
