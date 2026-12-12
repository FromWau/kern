package com.fromwau.kern.process

/**
 * Ends this process with [code], as Rust's `std::process::exit` does. It never returns, and [code] goes to the system
 * as it is: Linux and macOS keep its low 8 bits, so `exit(300)` ends with 44, and Windows keeps all 32.
 *
 * No `finally` block, no code after the call and no other coroutine or thread runs on. What the platform runs at exit
 * still runs: the JVM's shutdown hooks, and the C library's `atexit` handlers natively. So call it where nothing is
 * left to do. Under Node that means after every write has gone out: output still on its way to a pipe is lost when
 * Node exits, so end from kern:terminal's `Terminal.afterWrites`, which calls its block once Node has answered every
 * write:
 *
 * ```kotlin
 * terminal.afterWrites { written -> exit(if (written is Result.Success) 0 else 1) }
 * ```
 *
 * WASI ends with `proc_exit`. Under Node, the loader Kotlin generates for WASI lets `proc_exit` unwind as an
 * exception instead: a `catch` of `Throwable` catches it and the code after it runs on, and uncaught it ends Node with
 * 1. A WASI runtime such as wasmtime ends the process with [code].
 *
 * A browser page has no process to end: there it throws [UnsupportedOperationException], as Rust aborts on a target
 * without one.
 */
public fun exit(code: Int): Nothing = exitHere(code)

internal expect fun exitHere(code: Int): Nothing
