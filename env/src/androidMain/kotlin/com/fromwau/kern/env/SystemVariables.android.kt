package com.fromwau.kern.env

import android.system.Os
import com.fromwau.kern.path.OsString

// Through Os, which reads the live environment for one name and for all, whatever System.getenv() keeps, but hands it
// over decoded: no Android API gives the bytes of the live environment. A local unit test on the host JVM, where Os is
// a stub, reads the host's environment through System.getenv instead, decoded with the host JVM's locale.
internal actual fun variableHere(name: String): OsString? =
    (if (osWorks) Os.getenv(name) else System.getenv()[name])?.let(::OsString)

internal actual fun variablesHere(): Map<OsString, OsString> {
    if (!osWorks) return System.getenv().entries.associate { OsString(it.key) to OsString(it.value) }
    val variables = LinkedHashMap<OsString, OsString>()
    Os.environ().forEach(variables::putEntry)
    // A name decoded with U+FFFD for bytes that are not UTF-8 is not one getenv can find again.
    return variables.filterKeys { name -> name.toStringOrNull()?.let(Os::getenv) != null }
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
