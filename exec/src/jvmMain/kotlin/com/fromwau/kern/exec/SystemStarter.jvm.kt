package com.fromwau.kern.exec

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.text.decodeUtf8

public actual object SystemStarter : Starter {
    actual override fun start(command: Command): Result<Child, ExecError.StartError> {
        val name = command.argv.firstOrNull() ?: return Err(ExecError.EmptyCommand)
        command.unstartableReason()?.let { return Err(ExecError.InvalidCommand(command.argv, it)) }
        unableToStart?.let { return Err(ExecError.Unsupported(it)) }
        val environment = childEnvironment(command.environment, ::inheritedEnvironment)
        val workingDirectory = command.workingDirectory
        return lookUp(name, environment.valueOf("PATH")?.decodeUtf8(), workingDirectory).flatMap { program ->
            // posix_spawn does not tell a missing folder from a missing program. One that cannot be reached goes on to
            // the start, whose EACCES says so, as the native chdir's does.
            if (workingDirectory != null && folderState(workingDirectory.toString()) == FolderState.Missing) {
                Err(ExecError.WorkingDirectoryMissing(workingDirectory))
            } else {
                startFfmChild(command, program, environmentEntries(environment))
            }
        }
    }
}
