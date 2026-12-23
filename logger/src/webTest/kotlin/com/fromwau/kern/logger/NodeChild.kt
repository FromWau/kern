@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js

private const val CHILD = "KERN_LOGGER_CHILD"

/** Which test this process was started for by [runInChild], never empty there; empty in the one that runs them all. */
internal val childOf: String
    get() = variable(CHILD)

/**
 * Runs only the tests of [testClass] in a Node.js process of its own, where [childOf] is [name], for at most 20
 * seconds, with a stack of [stackKilobytes], or the usual one for null. Returns what it printed, or why it did not
 * end well.
 */
internal fun runInChild(
    name: String,
    testClass: String,
    stackKilobytes: Int? = null,
): ChildResult {
    // Else a child that runs the very test that started it would start the next one, without end.
    check(childOf.isEmpty()) { "a child process may not start another" }
    require(name.isNotEmpty()) { "a child without a name could not tell that it is one" }
    // The exit code, a line break and the output, as one text passes to Kotlin/JS and Kotlin/Wasm alike.
    val result = spawn(CHILD, name, testClass, stackKilobytes?.let { "--stack-size=$it" }.orEmpty())
    return ChildResult(result.substringBefore('\n').toIntOrNull(), result.substringAfter('\n'))
}

/** [exitCode] is null for a process that had to be ended. */
internal data class ChildResult(val exitCode: Int?, val output: String) {
    /**
     * The runner of Kotlin/Wasm exits with 0 after a failed test too, and only prints that it failed. Both runners exit
     * with 0 when no test matched.
     */
    val hasFailed: Boolean
        get() = exitCode != 0 || "testFailed" in output || !finishedTest.containsMatchIn(output)

    private companion object {
        val finishedTest = Regex("""testFinished|[1-9]\d* passing""")
    }
}

private fun variable(name: String): String = js("(globalThis.process.env[name] || '')")

// The runner of Kotlin/Wasm is in this process's arguments, while Mocha, which runs Kotlin/JS, leaves none there. Its
// `--include`s add up, so the child gets none of this process's.
private fun spawn(
    variable: String,
    name: String,
    test: String,
    nodeOption: String,
): String = js(
    """(() => {
        const process = globalThis.process;
        const runner = process.argv.length > 1
            ? [process.argv[1], '--include', '*.' + test + '.*']
            : ['../../node_modules/mocha/bin/mocha.js', 'kotlin/kern-logger-test.js', '--grep', test];
        const args = [...process.execArgv, ...(nodeOption ? [nodeOption] : []), ...runner];
        const options = { env: { ...process.env, [variable]: name }, timeout: 20000, encoding: 'utf8' };
        const child = process.getBuiltinModule('child_process').spawnSync(process.execPath, args, options);
        return child.status + '\n' + child.stdout + child.stderr;
    })()""",
)
