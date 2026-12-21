package com.fromwau.kern.env

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Paths
import java.util.Collections

internal actual fun variableHere(name: String): OsString? = startup[OsString(name)]

internal actual fun variablesHere(): Map<OsString, OsString> = startup

/** The environment the JVM started with, read-only. */
private val startup: Map<OsString, OsString> by lazy {
    val fromJdk = jdkVariables()
    val environ = if (hostOs == HostOs.Linux) environOf("/proc/self/environ") else null
    when {
        environ != null -> Collections.unmodifiableMap(redecoded(fromJdk, environ, jdkCharsets()))
        else -> Collections.unmodifiableMap(fromJdk.asOsStrings())
    }
}

/** These variables as the [OsString]s their text spells: on Windows the JDK's UTF-16, lone surrogates kept. */
private fun Map<String, String>.asOsStrings(): Map<OsString, OsString> =
    entries.associateTo(LinkedHashMap()) { OsString(it.key) to OsString(it.value) }

// A SecurityManager may refuse the environment; to this process there is then none to read.
private fun jdkVariables(): Map<String, String> = try {
    System.getenv()
} catch (_: SecurityException) {
    emptyMap()
}

/**
 * The variables of [environ], the bytes the process started with, kept as those bytes, as [fromJdk] confirms them. The
 * JDK decoded the same list with one of [charsets], its locale's, which is ASCII where none is set, and so it may read
 * two names alike; [environ] keeps them apart. Against the JDK's view: an entry it no longer holds was removed by a
 * host in-process before the JVM started and is left out; one whose value the JDK reads differently, under a name only
 * that entry reads as, was changed by such a host and takes the JDK's value as UTF-8; a name only the JDK holds was set
 * by one and is added as the JDK read it. Two host changes are missed: a value replaced by one the JDK's locale reads
 * the same, such as a non-ASCII value of the same length in an ASCII locale; and the removal or change of one of two
 * entries the JDK reads alike, since its view then cannot tell a removed entry from one it merely shadowed, so both are
 * kept as the process started with them.
 */
internal fun redecoded(
    fromJdk: Map<String, String>,
    environ: ByteArray,
    charsets: List<Charset>,
): Map<OsString, OsString> {
    val entries = entriesOf(environ)
    // How many entries each name the JDK may have read stands for: more than one, and the JDK kept one of them.
    val readers = HashMap<String, Int>()
    for (entry in entries) {
        for (name in entry.jdkNames(charsets)) readers[name] = (readers[name] ?: 0) + 1
    }
    val variables = LinkedHashMap<OsString, OsString>()
    val covered = HashSet<String>()
    for (entry in entries) {
        val names = entry.jdkNames(charsets)
        covered += names
        val jdkName = names.firstOrNull { it in fromJdk } ?: continue
        val jdkValue = fromJdk.getValue(jdkName)
        if (readers[jdkName] == 1 && !entry.valueReadsAs(jdkValue, charsets)) {
            variables.putIfAbsent(OsString.fromSystemBytes(entry.name), OsString(jdkValue))
        } else {
            variables.putEntry(entry)
        }
    }
    for ((val name = key, val value) in fromJdk) {
        if (name !in covered) variables.putIfAbsent(OsString(name), OsString(value))
    }
    return variables
}

/** This entry's name as each of [charsets] reads it. */
private fun EnvironmentEntry.jdkNames(charsets: List<Charset>): List<String> =
    charsets.map { String(name, it) }.distinct()

/** Whether this entry's value, decoded with one of [charsets], is [text]. */
private fun EnvironmentEntry.valueReadsAs(text: String, charsets: List<Charset>): Boolean =
    charsets.any { String(value, it) == text }

/** The charsets a JDK may have decoded the environment with: its locale's from 19 on, its default before. */
private fun jdkCharsets(): List<Charset> {
    val locale = try {
        Charset.forName(property("sun.jnu.encoding"))
    } catch (_: IllegalArgumentException) {
        null
    }
    return listOfNotNull(locale, Charset.defaultCharset()).distinct()
}

private fun property(name: String): String? = try {
    System.getProperty(name)
} catch (_: SecurityException) {
    null
}

private fun environOf(path: String): ByteArray? = try {
    Files.readAllBytes(Paths.get(path))
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}
