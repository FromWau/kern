package com.fromwau.kern.fs.test

/** A WASI runtime kern's WASI tests run on, each refusing some calls the other makes. */
internal enum class WasiRuntime(val buildName: String) {
    Node("node"),
    Wasmtime("wasmtime"),
    ;

    companion object {
        /** The runtime the build named [name], failing the test for a name it does not know. */
        fun named(name: String?): WasiRuntime = checkNotNull(entries.firstOrNull { it.buildName == name }) {
            "KERN_WASI_RUNTIME is $name, not one of ${entries.map { it.buildName }}: the build sets it per test task"
        }
    }
}
