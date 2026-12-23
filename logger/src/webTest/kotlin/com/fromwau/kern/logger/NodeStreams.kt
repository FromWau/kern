@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js

/** Keeps from Node.js what this process writes to [stdout] or to standard error until it is let go. */
internal class HeldStream(private val stdout: Boolean) {
    private val stream = holdStream(stdout)

    /** Hands Node.js what was held, which answers it as usual. */
    fun release() = endHold(stream, stdout, errorCode = "")

    /** Answers everything held with an error of [code], as a stream that fails does. */
    fun fail(code: String) = endHold(stream, stdout, code)
}

private fun holdStream(stdout: Boolean): JsAny = js(
    """(() => {
        const stream = stdout ? globalThis.process.stdout : globalThis.process.stderr;
        const held = [];
        stream.write = (chunk, encoding, callback) => {
            held.push([chunk, typeof encoding === 'function' ? encoding : callback]);
            return true;
        };
        return held;
    })()""",
)

private fun endHold(held: JsAny, stdout: Boolean, errorCode: String): Unit = js(
    """{
        const stream = stdout ? globalThis.process.stdout : globalThis.process.stderr;
        delete stream.write;
        for (const [chunk, callback] of held.splice(0)) {
            if (errorCode === '') stream.write(chunk, callback);
            else if (callback) callback(Object.assign(new Error(errorCode), { code: errorCode, errno: -32 }));
        }
    }""",
)

/** Has Node.js answer no write to standard output from now on. */
internal fun neverAnswerWrites(): Unit = js("{ globalThis.process.stdout.write = () => true; }")
