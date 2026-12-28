package com.fromwau.kern.process

import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.isSuccess

/** An exception whose `toString` throws, for a handler failure that cannot be reported. */
internal class Unprintable : Exception() {
    override fun toString(): String = throw IllegalStateException("cannot print")
}

/** Installs a stop, failing the child when it cannot. */
internal fun installStop(exitCode: Int?): ShutdownStop {
    val installed = stopOnShutdownRequest(exitCode)
    return checkNotNull(installed.getOrNull()) { "not installed: $installed" }
}

/** Installs [handler], which returns the exit code, failing the child when it cannot. */
internal fun installExiting(handler: (ShutdownRequest) -> Int) {
    val installed = exitOnShutdownRequest(handler)
    check(installed.isSuccess()) { "not installed: $installed" }
}

/** Installs [handler], failing the child when it cannot. */
internal fun install(
    exitCode: Int? = null,
    handler: (ShutdownRequest) -> Unit,
) {
    val installed = onShutdownRequest(exitCode, handler)
    check(installed.isSuccess()) { "not installed: $installed" }
}
