@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.spawn.kern_exec_environment
import com.fromwau.kern.result.Result
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.readBytes
import platform.posix.strlen

public actual object SystemStarter : Starter {
    actual override fun start(command: Command): Result<Child, ExecError.StartError> =
        startChecked(command, ::inheritedEnvironment) { name, program, environment ->
            startLinuxChild(command, name, program, environment)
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
