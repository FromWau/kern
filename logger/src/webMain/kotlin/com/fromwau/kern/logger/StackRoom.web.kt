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

internal actual val overflowThrows: Boolean get() = true

internal actual fun makeRoomForLog(): Unit = requireLevels(LOADING_LEVELS)

internal actual fun makeRoomForLogger(): Unit = requireLevels(LOADING_LEVELS)

internal actual fun makeRoomForEntry(): Unit = requireLevels(LOADING_LEVELS)

internal actual fun makeRoomForThrow(): Unit = requireLevels(LOADING_LEVELS)

internal actual fun makeRoomForRendering(): Unit = requireLevels(LOADING_LEVELS)

/**
 * Fails here unless the stack has room for [count] calls. They are JavaScript on Wasm too: one takes 88 bytes, or 64
 * once compiled, while a level of [requireStackRoom] on Wasm shrinks to a fraction, until 1500 of them were too few.
 */
internal fun requireLevels(count: Int): Unit =
    js("{ const level = (left) => left === 0 ? 0 : 1 + level(left - 1); level(count); }")
