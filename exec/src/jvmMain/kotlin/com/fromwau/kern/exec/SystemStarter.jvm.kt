package com.fromwau.kern.exec

import com.fromwau.kern.result.Result

public actual object SystemStarter : Starter {
    actual override fun start(command: Command): Result<Child, ExecError.StartError> =
        startChecked(
            command,
            ::inheritedEnvironment,
            unsupported = { unableToStart?.let(ExecError.Unsupported::Platform) },
        ) { name, program, environment ->
            FfmStarter.start(command, name, program, environment)
        }
}
