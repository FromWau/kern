package com.fromwau.kern.test.support

/** A command line that runs the WASI [module], a `.wasm` file's path, under the wasmtime the build names. */
public fun wasmtimeCommand(module: String): List<String> {
    val wasmtime = checkNotNull(System.getenv("KERN_WASMTIME")) {
        "KERN_WASMTIME is not set: run the tests through Gradle"
    }
    return listOf(wasmtime, "run", "-W", "function-references,gc,exceptions", module)
}
