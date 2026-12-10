package com.fromwau.kern.env

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs

/**
 * Environment variables, read one by name or all at once.
 *
 * Code that reads variables takes a [Variables], so the program hands it [SystemVariables] and a test a fake with the
 * variables it chooses:
 *
 * ```kotlin
 * fun locale(variables: Variables): String? = variables["LC_ALL"] ?: variables["LANG"]
 *
 * locale(SystemVariables)
 * ```
 */
public interface Variables {
    /** The value of the variable [name], or null when it is not set. A variable set to nothing is `""`. */
    public operator fun get(name: String): String?

    /** Every variable that is set, by name. */
    public fun all(): Map<String, String>
}

/**
 * This process's environment, read anew on every call except on the JVM, which reads one copy. A name that is empty or
 * holds `=` or NUL is never set. On a Windows host a name matches in any case, in a native build, on the JVM and on
 * Node alike, as Windows, `System.getenv(name)` and Node's `process.env` match it: each UTF-16 unit by its one-to-one
 * uppercase, so `ß` is not `SS`. Of two stored names that match, the first [all] lists counts, and [all] keeps each
 * name as stored. On every other host a name matches exactly, as POSIX has it.
 *
 * On the JVM it is the copy the JDK takes once, by its first read of the environment, which a variable set since
 * through native code does not reach. A JVM on Linux reads names and values as UTF-8 whatever its locale, except a
 * variable a host process set or changed before starting the JVM, which keeps the JDK's reading; a JVM elsewhere
 * decodes with its locale, as `System.getenv` does. Android reads the live environment through `Os`, which decodes it
 * as Android's JNI does; a local unit test, where `Os` is a stub, reads the host JVM's environment through
 * `System.getenv`. On macOS, iOS, tvOS and watchOS [all] takes its names from Foundation's list, which Apple describes
 * as the environment the process was launched with, and reads each value live: it may lack a variable set since.
 *
 * Values are text. A value whose bytes are not UTF-8 reads with U+FFFD (`�`) in their place, except on Android, where
 * Android's JNI decodes it; a child that kern:exec starts with `Environment.Inherit` still gets the original bytes.
 * Node and WASI read what their host passed; a browser page has no environment, so nothing is set there.
 *
 * On Linux, Android, Android native and Apple it reads the process's environment as `getenv` does, without a lock: do
 * not run it while another thread changes the environment with `setenv`, `putenv`, `unsetenv` or Android's `Os.setenv`.
 */
public object SystemVariables : Variables {
    override fun get(name: String): String? = variableNamed(name, hostOs, ::variableHere, ::variablesHere)

    override fun all(): Map<String, String> = variablesHere().named()
}

/**
 * The value of the variable [name] by kern's one rule for comparing names, which every platform's lookup goes through:
 * on a Windows [host] a name matches in any case, as Windows compares it, and the first of [all] that matches counts;
 * on any other host only the exact name matches, as POSIX has it, and [exact] alone looks it up.
 */
internal fun variableNamed(
    name: String,
    host: HostOs,
    exact: (String) -> String?,
    all: () -> Map<String, String>,
): String? = when {
    // getenv matches a name up to its "=", so "A=B" would read A's value if it starts with "B=".
    !isVariableName(name) -> null
    host == HostOs.Windows -> all().entries.firstOrNull { sameNameOnWindows(it.key, name) }?.value
    else -> exact(name)
}

/**
 * Whether two names are one on Windows, which uppercases each UTF-16 unit by its own table, one unit to one, without a
 * locale (`CompareStringOrdinal` ignoring case). `equals(ignoreCase = true)` would also lowercase, matching `k` to the
 * Kelvin sign, and `uppercase()` would expand `ß` to `SS`.
 */
private fun sameNameOnWindows(
    stored: String,
    asked: String,
): Boolean =
    stored.length == asked.length && stored.indices.all { stored[it].uppercaseChar() == asked[it].uppercaseChar() }

/**
 * The variable [name], a name [isVariableName] accepts, looked up by its exact spelling; null when it is not set. Asked
 * only on a host that compares names exactly.
 */
internal expect fun variableHere(name: String): String?

/** Every variable this platform holds, names [isVariableName] refuses possibly among them. */
internal expect fun variablesHere(): Map<String, String>
