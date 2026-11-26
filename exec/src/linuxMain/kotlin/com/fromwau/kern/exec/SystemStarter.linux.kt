@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.spawn.kern_exec_environment
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.text.decodeUtf8
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.readBytes
import platform.posix.strlen

public actual object SystemStarter : Starter {
    actual override fun start(command: Command): Result<Child, ExecError.StartError> {
        val name = command.argv.firstOrNull() ?: return Err(ExecError.EmptyCommand)
        command.unstartableReason()?.let { return Err(ExecError.InvalidCommand(command.argv, it)) }
        val environment = childEnvironment(command.environment, ::inheritedEnvironment)
        return lookUp(name, environment.valueOf("PATH")?.decodeUtf8(), command.workingDirectory).flatMap { program ->
            startLinuxChild(command, name, program, environmentEntries(environment))
        }
    }
}

/** This process's `NAME=value` entries as the bytes it holds, in `environ`'s order. */
private fun inheritedEnvironment(): List<ByteArray> {
    val entries = kern_exec_environment() ?: return emptyList()
    val found = mutableListOf<ByteArray>()
    var index = 0
    while (true) {
        val entry = entries[index++] ?: return found
        found += entry.readBytes(strlen(entry).toInt())
    }
}
