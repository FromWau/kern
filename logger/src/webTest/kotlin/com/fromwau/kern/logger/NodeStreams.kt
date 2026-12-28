@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js

/**
 * Keeps what this process writes to [stdout] or to standard error until it is let go, and answers no write before, as
 * Node.js does with a pipe that is full.
 */
internal class HeldStream(private val stdout: Boolean) {
    private val stream = holdStream(stdout)

    /** Hands Node.js what was held, which answers it as usual. */
    fun release() = endHold(stream, stdout, errorCode = "")

    /** Hands Node.js the oldest write held and goes on holding the rest. */
    fun releaseOne() = releaseFirst(stream, stdout)

    /** Answers everything held with an error of [code], as a stream that fails does. */
    fun fail(code: String) = endHold(stream, stdout, code)
}

private fun holdStream(stdout: Boolean): JsAny = js(
    """(() => {
        const stream = stdout ? globalThis.process.stdout : globalThis.process.stderr;
        const held = [];
        // Between the stream and its class, as a function put on the stream itself would be one of the app's.
        const holding = Object.create(Object.getPrototypeOf(stream));
        holding.write = (chunk, encoding, callback) => {
            held.push([chunk, typeof encoding === 'function' ? encoding : callback]);
            return true;
        };
        Object.setPrototypeOf(stream, holding);
        return held;
    })()""",
)

private fun releaseFirst(held: JsAny, stdout: Boolean): Unit = js(
    """{
        const stream = stdout ? globalThis.process.stdout : globalThis.process.stderr;
        const [chunk, callback] = held.shift();
        Object.getPrototypeOf(Object.getPrototypeOf(stream)).write.call(stream, chunk, callback);
    }""",
)

private fun endHold(held: JsAny, stdout: Boolean, errorCode: String): Unit = js(
    """{
        const stream = stdout ? globalThis.process.stdout : globalThis.process.stderr;
        const holding = Object.getPrototypeOf(stream);
        if (Object.hasOwn(holding, 'write') && !Object.hasOwn(holding, 'constructor')) {
            Object.setPrototypeOf(stream, Object.getPrototypeOf(holding));
        }
        for (const [chunk, callback] of held.splice(0)) {
            if (errorCode === '') stream.write(chunk, callback);
            else if (callback) callback(Object.assign(new Error(errorCode), { code: errorCode, errno: -32 }));
        }
    }""",
)

/** Replaces the function that writes to standard output by one that keeps the text and answers nobody. */
internal fun captureWrites(): Unit = js("{ globalThis.process.stdout.write = () => true; }")

/** Replaces the function that writes to standard output by one that passes the text on but not who waits for it. */
internal fun forwardWritesWithoutAnswer(): Unit = js(
    """{
        const stdout = globalThis.process.stdout;
        const write = stdout.write.bind(stdout);
        stdout.write = text => write(text);
    }""",
)
