@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js

/**
 * Measured on Node.js, on JS and Wasm alike: with 450, the first logger made on a full stack still broke
 * `Dispatchers.Default` for the whole app, and with 600 nothing broke. What a full stack cuts off as it loads stays
 * broken for good, in the libraries too.
 */
private const val LOADING_LEVELS = 1000

// On JS two of these levels take as much stack as one of [use].
internal actual fun isRoomChecked(depth: Int): Boolean {
    requireLevels(2 * depth)
    return true
}

internal actual fun makeRoomForLog(): Unit = requireLevels(LOADING_LEVELS)

internal actual fun makeRoomForLogger(): Unit = requireLevels(LOADING_LEVELS)

internal actual fun makeRoomForEntry(): Unit = requireLevels(LOADING_LEVELS)

internal actual fun makeRoomForThrow(): Unit = requireLevels(LOADING_LEVELS)

internal actual fun makeRoomForRendering(): Unit = requireLevels(LOADING_LEVELS)

/**
 * Fails here unless the stack has room for [count] calls. They are JavaScript on Wasm too, where one takes 64 to
 * 106 bytes, by the version of Node.js and whether it is compiled yet. A level in Kotlin/Wasm shrinks to a fraction as
 * it is compiled, and then even 1500 are too few.
 */
internal fun requireLevels(count: Int) {
    // Not the engine's error, which Kotlin/Wasm cannot catch.
    if (!hasLevels(count)) throw IllegalStateException("the stack is nearly full")
}

private fun hasLevels(count: Int): Boolean = js(
    """(() => {
        const level = (left) => left === 0 ? 0 : 1 + level(left - 1);
        try {
            level(count);
            return true;
        } catch (e) {
            return false;
        }
    })()""",
)
