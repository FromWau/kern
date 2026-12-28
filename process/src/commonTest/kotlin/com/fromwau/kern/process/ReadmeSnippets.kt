package com.fromwau.kern.process

import com.fromwau.kern.result.Result
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.isSuccess
import com.fromwau.kern.result.onError
import com.fromwau.kern.terminal.BROKEN_PIPE_EXIT
import com.fromwau.kern.terminal.Terminal
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.terminal.defaultTerminal

// The README's samples, compiled here so they keep compiling without warnings. Nothing calls them.

private fun countingUntilAShutdownRequestExitsZero() {
    val stop = stopOnShutdownRequest(exitCode = 0)
        .onError { println("shutdown requests are not handled: $it") }
        .getOrNull() ?: return
    var rounds = 0L
    while (!stop.requested) rounds++
    println("${stop.request} after $rounds rounds")
}

private class Server {
    fun stop() = Unit

    fun saveSessions() = true

    fun awaitTermination() = Unit
}

private fun startServer() = Server()

private fun stoppingAServer() {
    val server = startServer()
    onShutdownRequest { server.stop() }
        .onError { println("shutdown requests are not handled: $it") }
    server.awaitTermination()
}

private fun exitCodeAfterTheCleanup(server: Server) {
    exitOnShutdownRequest { if (server.saveSessions()) 0 else 3 }
        .onError { println("shutdown requests are not handled: $it") }
}

private fun handlingEveryError(server: Server) {
    when (val installed = onShutdownRequest { server.stop() }) {
        is Result.Success -> Unit
        is Result.Error -> when (val error = installed.error) {
            ShutdownError.AlreadyInstalled -> println("another part of the program already handles shutdown requests")
            is ShutdownError.ExitCodeOutOfRange -> println("exit code ${error.exitCode} is outside 0..255")
            ShutdownError.AlreadyShuttingDown -> println("the JVM is already shutting down")
            ShutdownError.Unsupported -> println("this platform sends no shutdown requests")
            is ShutdownError.MissingModule -> println("add ${error.module} to the JVM image")
            is ShutdownError.Reserved -> println("the JVM keeps ${error.requests} for itself")
            ShutdownError.OutOfResources -> println("out of resources")
            is ShutdownError.System -> println("the system refused: ${error.code}")
        }
    }
}

private class WithExitCode(private val source: ShutdownSource, private val code: Int) : ShutdownSource {
    override fun onShutdownRequest(
        exitCode: Int?,
        handler: (ShutdownRequest) -> Unit,
    ): Result<Unit, ShutdownError> = source.onShutdownRequest(exitCode ?: code, handler)

    override fun exitOnShutdownRequest(handler: (ShutdownRequest) -> Int): Result<Unit, ShutdownError> =
        source.exitOnShutdownRequest(handler)

    override fun stopOnShutdownRequest(exitCode: Int?): Result<ShutdownStop, ShutdownError> =
        source.stopOnShutdownRequest(exitCode ?: code)
}

private class LibraryServer(source: ShutdownSource)

private fun wrappingSystemShutdownSource(): LibraryServer {
    val server = LibraryServer(WithExitCode(systemShutdownSource(), code = 0))
    return server
}

private fun processNextJob() = Unit

private fun deleteTempFiles() = Unit

private fun stoppingAWorkerLoop() {
    val stop = stopOnShutdownRequest()
        .onError { println("shutdown requests are not handled: $it") }
        .getOrNull()
    try {
        while (stop?.requested != true) processNextJob()
    } finally {
        deleteTempFiles()
    }
}

// kotlin.system.exitProcess exists on the JVM and natively only, and these samples compile for every target.
private fun exitProcess(code: Int): Nothing = error("exit $code")

private fun printReport(terminal: Terminal) = terminal.out("report\n")

private fun removeTemporaryFiles() = Unit

private fun writesToAClosedPipe() {
    val terminal = defaultTerminal()
    handleWriteSignals().onError { terminal.err("a closed pipe still ends this program: $it\n") }
    printReport(terminal)
    terminal.afterWrites { written ->
        removeTemporaryFiles()
        if (written.errorOrNull() is WriteError.BrokenPipe) {
            endByBrokenPipe()
            exitProcess(BROKEN_PIPE_EXIT)
        }
        exitProcess(if (written.isSuccess()) 0 else 1)
    }
}

private fun endingAfterTheLastWrite() {
    val terminal = defaultTerminal()
    terminal.out("done\n")
    terminal.afterWrites { written -> exit(if (written is Result.Success) 0 else 1) }
}
