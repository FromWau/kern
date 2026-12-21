package com.fromwau.kern.env

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.printed
import com.fromwau.kern.path.toWideString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.text.wellFormed

/**
 * Environment variables, read one by name or all at once, the shape of Rust's `std::env::var_os`, `vars_os`, `var` and
 * `vars`.
 *
 * Code that reads variables takes a [Variables], so the program hands it [SystemVariables] and a test a [MapVariables]
 * with the variables it chooses:
 *
 * ```kotlin
 * fun locale(variables: Variables): String? = variables["LC_ALL"].getOrNull() ?: variables["LANG"].getOrNull()
 *
 * locale(SystemVariables)
 * ```
 */
public interface Variables {
    /**
     * The value of the variable [name] as the system holds it, or null when it is not set, as Rust's `var_os` reads it.
     * A variable set to nothing is an empty [OsString].
     */
    public fun getOs(name: String): OsString?

    /** Every variable that is set, names and values as the system holds them, as Rust's `vars_os` lists them. */
    public fun allOs(): Map<OsString, OsString>

    /**
     * The value of the variable [name] as text, as Rust's `var` reads it: [VariableError.NotPresent] when it is not
     * set, [VariableError.NotText] when its value is not valid Unicode. It adds no lossy decoding of its own; where the
     * platform hands over only decoded text (see [SystemVariables]), a part that is not text is already U+FFFD and
     * reads as text.
     */
    public operator fun get(name: String): Result<String, VariableError> {
        val value = getOs(name) ?: return Err(VariableError.NotPresent)
        return value.toStringOrNull()?.let(::Ok) ?: Err(VariableError.NotText(value))
    }

    /**
     * Every variable that is set as text, in the order [allOs] lists them, as Rust's `vars` reads them:
     * [VariablesError.NotText] for the first whose name or value is not valid Unicode, where Rust's `vars` panics. It
     * adds no lossy decoding of its own, as [get] adds none.
     */
    public fun all(): Result<Map<String, String>, VariablesError> {
        val text = LinkedHashMap<String, String>()
        for ((val name = key, val value) in allOs()) {
            val textName = name.toStringOrNull()
            val textValue = value.toStringOrNull()
            if (textName == null || textValue == null) return Err(VariablesError.NotText(name, value))
            text[textName] = textValue
        }
        return Ok(text)
    }
}

/** Why [Variables.get] has no text to give, as Rust's `VarError` says. */
public sealed interface VariableError : ResultError {
    /** The variable is not set. */
    public data object NotPresent : VariableError

    /** The variable is set to [value], which is not valid Unicode: bytes outside UTF-8, or a lone surrogate. */
    public data class NotText(val value: OsString) : VariableError {
        override fun toString(): String = printed("NotText", "value" to value)
    }
}

/** Why [Variables.all] has no text to give. */
public sealed interface VariablesError : ResultError {
    /** The variable [name] is set to [value], and one of them is not valid Unicode. */
    public data class NotText(val name: OsString, val value: OsString) : VariablesError {
        override fun toString(): String = printed("NotText", "name" to name, "value" to value)
    }
}

/**
 * This process's environment, read anew on every call except on the JVM, which reads one copy. A name that is empty or
 * holds `=` or NUL is never set. [allOs] leaves out an entry whose name starts with `=`, such as Windows' hidden
 * per-drive `=C:`, which Rust's `vars_os` lists: no call to [getOs] could ask for it. On a Windows host a name matches
 * in any case, in a native build, on the JVM and on Node alike, as Windows, `System.getenv(name)` and Node's
 * `process.env` match it: each UTF-16 unit by its one-to-one uppercase, so `ß` is not `SS`. Of two stored names that
 * match, the first [allOs] lists counts, and [allOs] keeps each name as stored. On every other host a name matches
 * exactly, as POSIX has it, and so under WASI whatever the host, which WASI does not tell: there `PATH` misses a
 * Windows host's `Path`.
 *
 * Names and values are kept as the system holds them, so one that is not valid text survives: the bytes on Linux,
 * Android, Android native, Apple and WASI, the UTF-16 units on Windows, lone surrogates included. Where the platform
 * hands over only decoded text, each part that is not text is one U+FFFD (`�`) already:
 *
 * - The JVM reads the copy the JDK takes once, by its first read of the environment, which a variable set since
 *   through native code does not reach. A JVM on Linux reads the bytes the process started with from
 *   `/proc/self/environ`, as the JDK confirms them, whatever its locale; a variable a host process set or changed
 *   before starting the JVM keeps the JDK's reading. A JVM elsewhere decodes with its locale, as `System.getenv` does.
 * - Node decodes `process.env` as UTF-8; `/proc/self/environ` would not follow a change to `process.env`.
 * - On macOS, iOS, tvOS and watchOS [allOs] takes its names from Foundation's list, which Apple describes as the
 *   environment the process was launched with and which decodes them, and reads each value live as bytes: it may lack
 *   a variable set since.
 * - A browser page has no environment, so nothing is set there.
 *
 * Android reads the live environment as bytes, through a small JNI library env's AAR holds for arm64-v8a,
 * armeabi-v7a, x86 and x86_64, so a variable set since, through `Os.setenv` or native code, is seen. Should the app
 * lack that library for its device's ABI, it reads through `Os` instead, whose libcore code hands each entry it reads
 * to JNI's `NewStringUTF`: there an entry that is not Modified UTF-8, which only native code can set, aborts the
 * process under CheckJNI (on in a debuggable app and on the emulator) when [allOs] or a read of that name reaches it,
 * and reads as whatever ART's conversion makes of it otherwise. A local unit test, where `Os` is a stub, reads the
 * host JVM's environment through `System.getenv`.
 *
 * On Linux, Android, Android native and Apple it reads the process's environment as `getenv` does, without a lock: do
 * not run it while another thread changes the environment with `setenv`, `putenv`, `unsetenv` or Android's `Os.setenv`.
 */
public object SystemVariables : Variables {
    override fun getOs(name: String): OsString? = variableNamed(name, hostOs, ::variableHere, ::variablesHere)

    override fun allOs(): Map<OsString, OsString> = variablesHere().named()
}

/**
 * The value of the variable [name] by kern's one rule for comparing names, which every platform's lookup goes through:
 * on a Windows [host] a name matches in any case, as Windows compares it, and the first of [all] that matches counts;
 * on any other host only the exact name matches, as POSIX has it, and [exact] alone looks it up.
 */
internal fun variableNamed(
    name: String,
    host: HostOs,
    exact: (String) -> OsString?,
    all: () -> Map<OsString, OsString>,
): OsString? = when {
    // getenv matches a name up to its "=", so "A=B" would read A's value if it starts with "B=".
    name.isEmpty() || '=' in name || '\u0000' in name -> null
    host == HostOs.Windows -> all().entries.firstOrNull { sameNameOnWindows(it.key.toWideString(), name) }?.value
    // A C string would carry a lone surrogate as U+FFFD, the name of another variable; its own units name it exactly.
    name.wellFormed() != name -> all()[OsString(name)]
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
 * The variable [name], a name that is not empty and holds no `=`, NUL or lone surrogate, looked up by its exact
 * spelling; null when it is not set. Asked only on a host that compares names exactly.
 */
internal expect fun variableHere(name: String): OsString?

/** Every variable this platform holds, names no lookup reads possibly among them. */
internal expect fun variablesHere(): Map<OsString, OsString>
