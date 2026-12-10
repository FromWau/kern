package com.fromwau.kern.env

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
 * holds `=` or NUL is never set. A name matches exactly as stored, on Windows too, although Windows itself ignores
 * case.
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
    // getenv matches a name up to its "=", so "A=B" would read A's value if it starts with "B=".
    override fun get(name: String): String? = if (isVariableName(name)) variableHere(name) else null

    override fun all(): Map<String, String> = variablesHere().named()
}

/** The variable [name], a name [isVariableName] accepts, as this platform reads it; null when it is not set. */
internal expect fun variableHere(name: String): String?

/** Every variable this platform holds, names [isVariableName] refuses possibly among them. */
internal expect fun variablesHere(): Map<String, String>
