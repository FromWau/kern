@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals

private const val IN_CHILD = "KERN_FULL_STACK_CHILD"

private fun isChild(name: String): Boolean = js("name in globalThis.process.env")

/**
 * Runs only [test] in a Node.js process of its own and returns its exit code. The runner of Kotlin/Wasm is in this
 * process's arguments, while Mocha, which runs Kotlin/JS, leaves none there.
 */
private fun exitOfChild(
    name: String,
    test: String,
): Int = js(
    """(() => {
        const process = globalThis.process;
        const runner = process.argv.length > 1
            ? [...process.argv.slice(1), '--include', '*.' + test + '.*']
            : ['../../node_modules/mocha/bin/mocha.js', 'kotlin/kern-logger-test.js', '--grep', test];
        const args = [...process.execArgv, ...runner];
        const options = { env: { ...process.env, [name]: '1' }, timeout: 30000, stdio: 'ignore' };
        const status = process.getBuiltinModule('child_process').spawnSync(process.execPath, args, options).status;
        return status === null ? -1 : status;
    })()""",
)

// In JavaScript, as Kotlin/Wasm cannot catch the engine's error for a full stack.
private fun returns(block: () -> Unit): Boolean = js("(() => { try { block(); return true; } catch (e) { return false; } })()")

class FullStackWebTest {
    // In a process of its own, as no other test may have used the logger there.
    @Test
    fun `a logger first used on a full stack works from then on`() {
        if (isChild(IN_CHILD)) return useOnFullStack()
        assertEquals(0, exitOfChild(IN_CHILD, "FullStackWebTest"))
    }

    private fun useOnFullStack() {
        var depth = DEEPEST
        while (depth > 0 && !returns { val _ = atDepth(depth) { Log.tag("app").i { "deep" } } }) depth -= STEP
        var last = ""
        val sink = LogSink("last") { entry, _ ->
            last = entry.message
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        Log.tag("app").i { "after" }
        assertEquals(Ok(Flushed.FullyWritten), Log.flush())
        assertEquals("after", last)
    }

    private fun atDepth(
        depth: Int,
        block: () -> Unit,
    ): Int {
        if (depth == 0) {
            block()
            return 0
        }
        return atDepth(depth - 1, block) + 1
    }

    private companion object {
        const val DEEPEST = 20_000

        // Less than loading takes, so one step stops halfway through it.
        const val STEP = 50
    }
}
