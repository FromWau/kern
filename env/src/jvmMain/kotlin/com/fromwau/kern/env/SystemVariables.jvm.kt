package com.fromwau.kern.env

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.text.decodeUtf8
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Paths
import java.util.Collections

public actual object SystemVariables : Variables {
    actual override fun get(name: String): String? = if (isVariableName(name)) startup[name] else null

    actual override fun all(): Map<String, String> = startup
}

/** The environment the JVM started with, read-only. */
private val startup: Map<String, String> by lazy {
    val fromJdk = jdkVariables().named()
    val environ = if (hostOs == HostOs.Linux) environOf("/proc/self/environ") else null
    when {
        environ != null -> Collections.unmodifiableMap(redecoded(fromJdk, environ, jdkCharsets()))
        else -> Collections.unmodifiableMap(fromJdk)
    }
}

// A SecurityManager may refuse the environment; to this process there is then none to read.
private fun jdkVariables(): Map<String, String> = try {
    System.getenv()
} catch (_: SecurityException) {
    emptyMap()
}

/**
 * The variables of [environ], the bytes the process started with, read as UTF-8, as [fromJdk] confirms them. The JDK
 * decoded the same list with one of [charsets], its locale's, which is ASCII where none is set, and so it may read two
 * names alike; [environ] keeps them apart. Against the JDK's view: an entry it no longer holds was removed by a host
 * in-process before the JVM started and is left out; one whose value the JDK reads differently, under a name only that
 * entry reads as, was changed by such a host and takes the JDK's value; a name only the JDK holds was set by one and is
 * added as the JDK read it. A name that is not UTF-8 is left out, as on Linux native. Two host changes are missed: a
 * value replaced by one the JDK's locale reads the same, such as a non-ASCII value of the same length in an ASCII
 * locale; and the removal or change of one of two entries the JDK reads alike, since its view then cannot tell a
 * removed entry from one it merely shadowed, so both are kept as the process started with them.
 */
internal fun redecoded(fromJdk: Map<String, String>, environ: ByteArray, charsets: List<Charset>): Map<String, String> {
    val entries = entriesOf(environ)
    // How many entries each name the JDK may have read stands for: more than one, and the JDK kept one of them.
    val readers = HashMap<String, Int>()
    for (entry in entries) {
        for (name in entry.jdkNames(charsets)) readers[name] = (readers[name] ?: 0) + 1
    }
    val variables = LinkedHashMap<String, String>()
    val covered = HashSet<String>()
    for (entry in entries) {
        val names = entry.jdkNames(charsets)
        covered += names
        val jdkName = names.firstOrNull { it in fromJdk } ?: continue
        val jdkValue = fromJdk.getValue(jdkName)
        if (readers[jdkName] == 1 && !entry.valueReadsAs(jdkValue, charsets)) {
            entry.utf8Name()?.let { variables.putIfAbsent(it, jdkValue) }
        } else {
            variables.putEntry(entry)
        }
    }
    for ((name, value) in fromJdk) if (name !in covered) variables.putIfAbsent(name, value)
    return variables
}

/** The `NAME=value` entries of [environ], each ending in a NUL, that have a name. */
private fun entriesOf(environ: ByteArray): List<ByteArray> {
    val entries = ArrayList<ByteArray>()
    var start = 0
    for (end in environ.indices) {
        if (environ[end] != 0.toByte()) continue
        if (end > start && environ[start] != '='.code.toByte()) entries += environ.copyOfRange(start, end)
        start = end + 1
    }
    return entries.filter { it.indexOf('='.code.toByte()) > 0 }
}

/** This entry's name as each of [charsets] reads it. */
private fun ByteArray.jdkNames(charsets: List<Charset>): List<String> {
    val separator = indexOf('='.code.toByte())
    return charsets.map { String(this, 0, separator, it) }.distinct()
}

/** Whether this entry's value, decoded with one of [charsets], is [text]. */
private fun ByteArray.valueReadsAs(text: String, charsets: List<Charset>): Boolean {
    val start = indexOf('='.code.toByte()) + 1
    return charsets.any { String(this, start, size - start, it) == text }
}

/** This entry's name as UTF-8, or null when its bytes are not UTF-8. */
private fun ByteArray.utf8Name(): String? {
    val bytes = copyOfRange(0, indexOf('='.code.toByte()))
    val name = bytes.decodeUtf8()
    return name.takeIf { it.encodeToByteArray().contentEquals(bytes) }
}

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
