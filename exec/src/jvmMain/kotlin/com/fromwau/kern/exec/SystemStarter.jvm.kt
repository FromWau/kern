package com.fromwau.kern.exec

import com.fromwau.kern.result.Result

public actual object SystemStarter : Starter {
    actual override fun start(command: Command): Result<Child, ExecError.StartError> =
        startChecked(command, ::inheritedEnvironment, unsupported = { unableToStart }) { name, program, environment ->
            startFfmChild(command, name, program, environment)
        }
}
