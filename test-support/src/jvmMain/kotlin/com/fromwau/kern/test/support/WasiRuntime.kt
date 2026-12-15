package com.fromwau.kern.test.support

/** A runtime the JVM tests run a WASI module under, the one the build names in [variable]. */
public enum class WasiRuntime(private val variable: String) {
    Node("KERN_NODE"),
    Wasmtime("KERN_WASMTIME"),
    ;

    /** A command line that runs the WASI [module], a `.wasm` file's path, under this runtime. */
    public fun command(module: String): List<String> = when (this) {
        Node -> listOf(
            executable(),
            "--disable-warning=ExperimentalWarning",
            "--input-type=module",
            "--eval",
            NODE_LOADER,
            module,
        )
        Wasmtime -> listOf(executable(), "run", "-W", "function-references,gc,exceptions", module)
    }

    private fun executable(): String =
        checkNotNull(System.getenv(variable)) { "$variable is not set: run the tests through Gradle" }
}

// The loader kern:process's exit KDoc shows, taking the module's path as its first argument.
private val NODE_LOADER = """
    import { WASI } from 'node:wasi';
    import { argv, env } from 'node:process';
    import { readFileSync } from 'node:fs';

    const wasi = new WASI({ version: 'preview1', args: argv.slice(1), env, returnOnExit: false });
    const module = new WebAssembly.Module(readFileSync(argv[1]));
    wasi.start(new WebAssembly.Instance(module, wasi.getImportObject()));
""".trimIndent()
