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
 * WASI ends with `proc_exit`. A WASI runtime such as wasmtime ends the process with [code], and so does Node when its
 * `WASI` is made with `returnOnExit: false`. The loader Kotlin generates for Node leaves that option out, and there
 * [code] is lost: Node ends with 0. Inside a `try` that catches `Throwable`, that `catch` receives the exit as an
 * exception and the program runs on. A `suspend fun main` that calls a suspend function runs its whole body inside such
 * a `catch`, so Node ends with 1 and an uncaught `WebAssembly.Exception`. Under Node, which kern's tests do not run
 * WASI on, run the module with a loader of your own:
 *
 * ```js
 * import { WASI } from 'node:wasi';
 * import { argv, env } from 'node:process';
 * import { readFileSync } from 'node:fs';
 *
 * const wasi = new WASI({ version: 'preview1', args: argv.slice(1), env, returnOnExit: false });
 * const module = new WebAssembly.Module(readFileSync(new URL('./your-app.wasm', import.meta.url)));
 * wasi.start(new WebAssembly.Instance(module, wasi.getImportObject()));
 * ```
 *
 * A browser page has no process to end: there it throws [UnsupportedOperationException], as Rust aborts on a target
 * without one.
 */
public fun exit(code: Int): Nothing = exitHere(code)

internal expect fun exitHere(code: Int): Nothing
