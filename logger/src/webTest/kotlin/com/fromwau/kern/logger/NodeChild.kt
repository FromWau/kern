@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlinx.coroutines.CompletableDeferred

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
    val result = spawn(CHILD, name, childArguments(testClass, stackKilobytes?.let { "--stack-size=$it" }.orEmpty()))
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

/** What reads the standard output of a [runPiped] child, which says with [reportToParent] that it begins to log. */
internal enum class PipeReader {
    /** Begins to read half a second after the child began to log. */
    LATE,

    /** Reads nothing while the child runs, and leaves the pipe open. */
    NONE,

    /** Closes the pipe once the child begins to log. */
    GONE,
}

/**
 * @param exitCode null for a process that had to be ended.
 * @param reports what the child gave to [reportToParent].
 * @param output the lines that were in the pipe, or came through it, without the space around them.
 * @param errors the child's standard error.
 */
internal data class PipedResult(
    val exitCode: Int?,
    val reports: List<String>,
    val output: List<String>,
    val errors: String,
)

/** [runInChild] without blocking this process, which reads the child's standard output as [reader] says. */
internal suspend fun runPiped(name: String, testClass: String, reader: PipeReader): PipedResult {
    check(childOf.isEmpty()) { "a child process may not start another" }
    val result = CompletableDeferred<PipedResult>()
    spawnPiped(CHILD, name, childArguments(testClass, ""), reader.name) { exitCode, reports, output, errors ->
        val _ = result.complete(
            PipedResult(exitCode.toIntOrNull(), reports.linesTrimmed(), output.linesTrimmed(), errors),
        )
    }
    return result.await()
}

private fun String.linesTrimmed(): List<String> = lines().map { it.trim() }.filter { it.isNotEmpty() }

/** Tells the parent of a [runPiped] child [text], at once and not through standard output. */
internal fun reportToParent(text: String): Unit =
    js("{ globalThis.process.getBuiltinModule('fs').writeSync(3, text + '\\n'); }")

internal fun exitNode(code: Int): Unit = js("{ globalThis.process.exit(code); }")

// The runner of Kotlin/Wasm is in this process's arguments, while Mocha, which runs Kotlin/JS, leaves none there. Its
// `--include`s add up, so the child gets none of this process's. Mocha's own limit for a test is off in a child, which
// has that of its parent.
private fun childArguments(test: String, nodeOption: String): JsAny = js(
    """(() => {
        const process = globalThis.process;
        const mocha = ['../../node_modules/mocha/bin/mocha.js', 'kotlin/kern-logger-test.js', '--timeout', '0'];
        const runner = process.argv.length > 1
            ? [process.argv[1], '--include', '*.' + test + '.*']
            : [...mocha, '--grep', test];
        return [...process.execArgv, ...(nodeOption ? [nodeOption] : []), ...runner];
    })()""",
)

private fun spawn(
    variable: String,
    name: String,
    args: JsAny,
): String = js(
    """(() => {
        const process = globalThis.process;
        const options = { env: { ...process.env, [variable]: name }, timeout: 20000, encoding: 'utf8' };
        const child = process.getBuiltinModule('child_process').spawnSync(process.execPath, args, options);
        return child.status + '\n' + child.stdout + child.stderr;
    })()""",
)

// Node.js reads what is left in the pipe once the child has ended. The fourth stream is the child's way to report.
private fun spawnPiped(
    variable: String,
    name: String,
    args: JsAny,
    reader: String,
    onEnd: (exitCode: String, reports: String, output: String, errors: String) -> Unit,
): Unit = js(
    """{
        const process = globalThis.process;
        const env = { ...process.env, [variable]: name };
        const options = { env, stdio: ['ignore', 'pipe', 'pipe', 'pipe'], timeout: 20000, killSignal: 'SIGKILL' };
        const child = process.getBuiltinModule('child_process').spawn(process.execPath, args, options);
        const output = child.stdout;
        const texts = { output: '', errors: '', reports: '' };
        const read = (stream, key) => new Promise(resolve => {
            stream.setEncoding('utf8');
            stream.on('data', text => { texts[key] += text; });
            stream.on('close', resolve);
        });
        const ended = [read(output, 'output'), read(child.stderr, 'errors'), read(child.stdio[3], 'reports')];
        output.pause();
        ended.push(new Promise(resolve => child.on('exit', resolve)));
        if (reader === 'LATE') child.stdio[3].once('data', () => setTimeout(() => output.resume(), 500));
        if (reader === 'GONE') child.stdio[3].once('data', () => output.destroy());
        Promise.all(ended).then(() => {
            onEnd(String(child.exitCode), texts.reports, texts.output, texts.errors);
        });
    }""",
)
