package com.fromwau.kern.env

import android.system.Os

// Through Os, which reads the live environment for one name and for all, whatever System.getenv() keeps. A local unit
// test on the host JVM, where Os is a stub, reads the host's environment through System.getenv instead, decoded with
// the host JVM's locale.
public actual object SystemVariables : Variables {
    // getenv matches a name up to its "=", so "A=B" would read A's value if it starts with "B=".
    actual override fun get(name: String): String? = when {
        !isVariableName(name) -> null
        osWorks -> Os.getenv(name)
        else -> fallback()[name]
    }

    actual override fun all(): Map<String, String> {
        if (!osWorks) return fallback()
        val variables = LinkedHashMap<String, String>()
        Os.environ().forEach(variables::putEntry)
        // A name decoded with U+FFFD for bytes that are not UTF-8 is not one getenv can find again.
        return variables.named().filterKeys { Os.getenv(it) != null }
    }
}

// In a local unit test on the host JVM android.jar's Os is a stub, while System is the JVM's own. The stub throws, or
// with unitTests.isReturnDefaultValues answers null where a real environ() never does; a host without libcore's native
// code fails to link it.
private val osWorks: Boolean by lazy {
    try {
        Os.environ() != null
    } catch (_: RuntimeException) {
        false
    } catch (_: LinkageError) {
        false
    }
}

/** The host JVM's environment, by exact name: `System.getenv(name)` on a Windows host would match any case. */
private fun fallback(): Map<String, String> = System.getenv().named()
