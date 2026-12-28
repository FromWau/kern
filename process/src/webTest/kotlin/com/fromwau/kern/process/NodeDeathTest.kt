@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.process

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.isSuccess
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals

/** How a Node process of its own ends, which runs [NodeDeathChildNodeTest] alone and does there what its mode says. */
class NodeDeathNodeTest {
    @Test
    fun `without an exit code a request ends the process by its signal once the handler and the exit listeners ran`() =
        assertEquals(death("SIGTERM", 143, "handled Terminate", "exit listener"), childDeath("handle"))

    @Test
    fun `with an exit code the process exits with it`() =
        assertEquals("exit 7: handled Terminate, exit listener", childDeath("handleWithCode"))

    @Test
    fun `a code the handler returns is the exit code`() =
        assertEquals("exit 3: handled Terminate, exit listener", childDeath("handleReturningCode"))

    @Test
    fun `a handler that throws still ends the process by the signal`() =
        assertEquals(death("SIGTERM", 143, "exit listener"), childDeath("throw"))

    @Test
    fun `a stop ends the process by the first request's signal at its exit`() =
        assertEquals(death("SIGHUP", 129, "stopped by Hangup", "exit listener"), childDeath("stop"))

    @Test
    fun `a second request ends the process at once by its own signal`() =
        assertEquals(death("SIGINT", 130), childDeath("stopTwice"))

    @Test
    fun `endByBrokenPipe ends the process by SIGPIPE`() = assertEquals(
        if (hostOs == HostOs.Windows) "exit 141: Error(error=Unsupported)" else "SIGPIPE: ",
        childDeath("brokenPipe"),
    )

    @Test
    fun `endByBrokenPipe after a request ends the process as the request does`() =
        assertEquals(death("SIGTERM", 143, "exit listener"), childDeath("brokenPipeAfterRequest"))
}

/** A death by [signal], which Windows does not have: there [code] is the exit code. */
private fun death(
    signal: String,
    code: Int,
    vararg said: String,
): String = (if (hostOs == HostOs.Windows) "exit $code: " else "$signal: ") + said.joinToString()

class NodeDeathChildNodeTest {
    @Test
    fun `the child does what its mode says`() {
        val mode = childMode().ifEmpty { return }
        val handler = { request: ShutdownRequest -> say("handled $request") }
        when (mode) {
            "handle" -> install(exitCode = null, handler)
            "handleWithCode" -> install(exitCode = 7, handler)
            "handleReturningCode" -> check(
                exitOnShutdownRequest { request ->
                    handler(request)
                    3
                }.isSuccess(),
            )
            "throw" -> install(exitCode = null) { error("a bug in the handler") }
        }
        when (mode) {
            "handle", "handleWithCode", "handleReturningCode", "throw" -> {
                onExit { say("exit listener") }
                emit("SIGTERM")
            }
            "stop" -> {
                val stop = installStop()
                onExit { say("exit listener") }
                emit("SIGHUP")
                say("stopped by ${stop.request}")
                exit(0)
            }
            "stopTwice" -> {
                val _ = installStop()
                onExit { say("exit listener") }
                emit("SIGTERM")
                emit("SIGINT")
            }
            "brokenPipe" -> {
                onExit { say("exit listener") }
                val refused = endByBrokenPipe()
                writeOut("$refused")
                removeExitListeners()
                exit(141)
            }
            "brokenPipeAfterRequest" -> {
                val _ = installStop()
                onExit { say("exit listener") }
                emit("SIGTERM")
                endByBrokenPipe()
                exit(141)
            }
        }
        say("still running")
        exit(99)
    }

    private fun install(
        exitCode: Int?,
        handler: (ShutdownRequest) -> Unit,
    ) = check(onShutdownRequest(exitCode, handler).isSuccess())

    private fun installStop(): ShutdownStop = checkNotNull(stopOnShutdownRequest().getOrNull())

    private fun say(text: String) = writeOut(text)
}

private const val MARK = "kern-child:"

private fun writeOut(text: String) = writeLine("$MARK$text")

/** `SIGNAL: lines` for a child that died by a signal, or `exit CODE: lines`, of the lines it said itself. */
private fun childDeath(mode: String): String {
    check(childMode().isEmpty()) { "a child process may not start another" }
    val ended = spawnChild(mode)
    val said = ended.substringAfter('\n')
        .lines()
        .filter { MARK in it }
        .joinToString { it.substringAfter(MARK).trim() }
    return "${ended.substringBefore('\n')}: $said"
}

private fun childMode(): String = js("(process.env.KERN_PROCESS_NODE_CHILD || '')")

private fun writeLine(text: String): Unit =
    js("{ process.getBuiltinModule('fs').writeSync(1, '\\n' + text + '\\n'); }")

private fun emit(signal: String): Unit = js("{ process.emit(signal, signal); }")

private fun onExit(listener: () -> Unit): Unit = js("{ process.on('exit', listener); }")

private fun removeExitListeners(): Unit = js("{ process.removeAllListeners('exit'); }")

// The runner of Kotlin/Wasm is in this process's arguments, while Mocha, which runs Kotlin/JS, leaves none there.
private fun spawnChild(mode: String): String = js(
    """(() => {
        const test = 'NodeDeathChildNodeTest';
        const mocha = ['../../node_modules/mocha/bin/mocha.js', 'kotlin/kern-process-test.js', '--timeout', '0'];
        const runner = process.argv.length > 1
            ? [process.argv[1], '--include', '*.' + test + '.*']
            : [...mocha, '--grep', test];
        const options = {
            env: { ...process.env, KERN_PROCESS_NODE_CHILD: mode },
            timeout: 20000, killSignal: 'SIGKILL', encoding: 'utf8',
        };
        const args = [...process.execArgv, ...runner];
        const child = process.getBuiltinModule('child_process').spawnSync(process.execPath, args, options);
        return (child.signal || 'exit ' + child.status) + '\n' + child.stdout;
    })()""",
)
