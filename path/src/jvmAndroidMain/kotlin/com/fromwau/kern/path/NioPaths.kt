package com.fromwau.kern.path

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.text.InternalKernApi
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.Charset
import java.nio.file.FileSystems
import java.nio.file.InvalidPathException
import java.nio.file.Paths
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

// The charset the JDK turns a path's text into bytes with: the locale's on Unix, ASCII under LANG=C.
private val jnuCharset: Charset? = try {
    System.getProperty("sun.jnu.encoding")?.let(Charset::forName) ?: Charsets.UTF_8
} catch (_: IllegalArgumentException) {
    null
}

private const val SLASH = '/'.code.toByte()

private val rootDirectory: java.nio.file.Path = Paths.get("/")

/**
 * This path as a java.nio path naming the same entry, or null when the units hold a NUL, the path is of another
 * flavour than the host's, or, on Windows, its units are not WTF-8, so its UTF-16 would name another entry, or nio
 * refuses it. Repeated and trailing separators are dropped, as nio's parser drops them; a relative path stays
 * relative, its `.` and `..` kept.
 *
 * On POSIX hosts a path the JDK's charset cannot spell (any name that is not UTF-8, or `café` under `LANG=C`, where
 * `Paths.get` throws `InvalidPathException`) is built from its file URI, each byte escaped, which the JDK decodes to
 * exactly those bytes (run on JDK 17, 21 and 27). On macOS so is any text beyond ASCII, which JDK 17's `Paths.get`
 * turns into NFD (JDK source, not run here). On Windows the UTF-16 text goes to `Paths.get` (JDK source, not run here).
 */
@InternalKernApi
public fun Path.toJavaPathOrNull(): java.nio.file.Path? = toJavaPathOrNull(hostFlavour)

/** [toJavaPathOrNull] on a host of [host]'s flavour, so a test reaches the Windows rules on any host. */
internal fun Path.toJavaPathOrNull(host: Flavour): java.nio.file.Path? {
    if (flavour != host) return null
    if (flavour == Flavour.Windows) {
        if (isRefusedAsNotWtf8()) return null
        return try {
            Paths.get(toWideString())
        } catch (_: InvalidPathException) {
            null
        }
    }
    // `%00` in a file URI is an IllegalArgumentException, and C would cut the path there anyway.
    if (units.contains(0)) return null
    val text = toStringOrNull()
    if (text != null && text.spellsExactly(units)) return Paths.get(text)
    if (units.isEmpty()) return Paths.get("")
    if (isAbsolute) return Paths.get(URI("file://${units.percentEscaped()}"))
    // Rooted at `/` and cut back, never relativized: relativize drops `.` and folds `a/..`.
    val rooted = Paths.get(URI("file:///${units.percentEscaped()}"))
    return rooted.subpath(0, rooted.nameCount)
}

/**
 * The path this java.nio path names, byte for byte, with no file system call for ASCII text or, off macOS, text a UTF-8
 * charset or a charset of one byte per character spells. On POSIX hosts any other path is read from its file URI, so a
 * name the JDK's charset cannot spell, or reads from more than one byte sequence, comes back as the bytes the system
 * holds; building that URI stats the path, or for a relative one the entry of that name at `/`. A relative path stays
 * relative. On macOS a JDK before 20, or one with `jdk.nio.path.useNormalizationFormD` set, hands the system every name
 * beyond ASCII in NFD; there the name comes back composed to NFC, as it was most likely written, which APFS opens as
 * the same entry.
 */
@InternalKernApi
public fun java.nio.file.Path.toKernPath(): Path {
    if (hostFlavour == Flavour.Windows || fileSystem.provider() != FileSystems.getDefault().provider()) {
        return Path(toString())
    }
    toString().spelledBytesOrNull(jnuCharset)?.let { return Path(it, Flavour.Posix) }
    // Rooted at `/`, not at the working directory: the JDK's own is decoded from `user.dir` and loses bytes.
    val bytes = (if (isAbsolute) this else rootDirectory.resolve(this)).toUri().rawPath.percentDecoded()
    val start = if (isAbsolute) 0 else 1
    // The URI of a folder ends in a `/` the path never had; one read from a link, such as `dir/`, had it.
    val added = bytes.size > start + 1 && bytes.last() == SLASH && !toString().endsWith('/')
    val end = if (added) bytes.size - 1 else bytes.size
    val named = bytes.copyOfRange(start, end)
    // APFS opens a name in either form, so the text as written is the NFC the JDK decomposed.
    return Path(if (jdkHandsPathsInNfd) named.composedToNfc() else named, Flavour.Posix)
}

/**
 * Whether a JDK of the [feature] release on [os], with `jdk.nio.path.useNormalizationFormD` set to [formD], hands the
 * system every path beyond ASCII in NFD: macOS's before JDK 20 always, and from 20 only when that property is set.
 */
internal fun handsPathsInNfd(
    os: HostOs,
    feature: Int,
    formD: String?,
): Boolean = os == HostOs.Apple.MacOs && (feature < 20 || formD == "" || formD.toBoolean())

private val jdkHandsPathsInNfd: Boolean by lazy {
    hostOs == HostOs.Apple.MacOs &&
        handsPathsInNfd(hostOs, javaFeatureVersion(), System.getProperty("jdk.nio.path.useNormalizationFormD"))
}

/** The running Java's feature release, `17` from `17` and `1` from `1.8`: Android's SDK has no `Runtime.version`. */
private fun javaFeatureVersion(): Int =
    System.getProperty("java.specification.version").orEmpty().substringBefore('.').toIntOrNull() ?: 0

/** These UTF-8 bytes composed to NFC, or the bytes as they are when they are not UTF-8. */
internal fun ByteArray.composedToNfc(): ByteArray {
    val text = try {
        decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        return this
    }
    return Normalizer.normalize(text, Normalizer.Form.NFC).encodeToByteArray()
}

private fun String.spellsExactly(units: ByteArray): Boolean =
    spelledBytesOrNull(jnuCharset)?.contentEquals(units) == true

/**
 * The bytes the JDK's charset spells this text with, or null when they may not be the bytes of the path it came from:
 * a U+FFFD stands for bytes the charset could not read, text that does not read back the same lost a character, and
 * beyond ASCII a charset other than UTF-8 may read one character from several byte sequences, as Big5 does, unless it
 * reads each character from one byte of its own, as ISO-8859-1 does.
 */
internal fun String.spelledBytesOrNull(charset: Charset?): ByteArray? {
    if (charset == null) return null
    if (charset != Charsets.UTF_8 && any { it.code >= 0x80 } && !charset.readsOneByteEach()) return null
    // JDK 17 on macOS turns every path beyond ASCII into NFD; 21 does when `jdk.nio.path.useNormalizationFormD` is set.
    if (hostOs == HostOs.Apple.MacOs && any { it.code >= 0x80 }) return null
    if (contains(REPLACEMENT)) return null
    val bytes = toByteArray(charset)
    return bytes.takeIf { String(it, charset) == this }
}

private const val REPLACEMENT = '\uFFFD'

private val oneByteEachByCharset = ConcurrentHashMap<Charset, Boolean>()

/** Whether this charset reads each character from one byte no other byte reads as it: not so for x-IBM874's Thai. */
private fun Charset.readsOneByteEach(): Boolean = oneByteEachByCharset.computeIfAbsent(this) {
    if (!canEncode() || newEncoder().maxBytesPerChar() != 1f) return@computeIfAbsent false
    val read = String(ByteArray(BYTE_VALUES) { it.toByte() }, this).filter { it != REPLACEMENT }
    read.length == read.toSet().size
}

private const val BYTE_VALUES = 256

private fun ByteArray.percentEscaped(): String = buildString {
    for (unit in this@percentEscaped) {
        if (unit == SLASH) {
            append('/')
        } else {
            append('%').append((unit.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
        }
    }
}

private fun String.percentDecoded(): ByteArray {
    val bytes = ByteArrayOutputStream(length)
    var at = 0
    while (at < length) {
        if (this[at] == '%') {
            bytes.write(substring(at + 1, at + 3).toInt(16))
            at += 3
        } else {
            bytes.write(this[at].code)
            at += 1
        }
    }
    return bytes.toByteArray()
}
