package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.printed
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.flatMap

/**
 * This program's arguments, without its own name, as the system holds them, as Rust's `std::env::args_os().skip(1)`
 * answers them: readable anywhere, and on the targets where Kotlin hands `main(args)` nothing. A word that is not
 * valid text survives: the bytes on Linux, Android native and WASI, the UTF-16 units on Windows, lone surrogates
 * included.
 *
 * Linux and Android native read `/proc/self/cmdline`. Windows splits the Unicode `GetCommandLineW` with
 * `CommandLineToArgvW`, so a word outside the ANSI code page arrives whole. WASI answers `args_get` without its first
 * word, the program's name. Kotlin's own Node.js loader for WASI passes Node's whole `process.argv` as the WASI
 * arguments, so under it the script's path comes first.
 *
 * Two platforms hand over only decoded text, in which each part that is not text is already one U+FFFD (`�`): Node
 * answers `process.argv` without its first two words, Node's path and the script's, on JS and wasmJs; Apple asks
 * Foundation's `NSProcessInfo.arguments`, which decodes them itself, as the C `argv` behind it is not reachable on
 * every Apple target. The JVM and Android hand the arguments to `main` alone, and a browser page has none:
 * [ArgumentsError.Unsupported].
 */
public fun argumentsOs(): Result<List<OsString>, ArgumentsError> = argumentsHere()

/**
 * This program's arguments as text, without its own name, as Rust's `std::env::args().skip(1)` answers them: as
 * [argumentsOs] reads them, and [ArgumentsError.NotText] for the first word that is not valid Unicode. It adds no lossy
 * decoding of its own; on Node and Apple, which hand over only decoded text, a part that is not text is already U+FFFD
 * and reads as text.
 *
 * ```kotlin
 * fun main(args: Array<String>) {
 *     val words = args.toList().ifEmpty { arguments().getOrElse { emptyList() } }
 * }
 * ```
 */
public fun arguments(): Result<List<String>, ArgumentsError> = argumentsOs().flatMap { words ->
    val text = words.map { it.toStringOrNull() }
    when (val index = text.indexOf(null)) {
        -1 -> Ok(text.requireNoNulls())
        else -> Err(ArgumentsError.NotText(index, words[index]))
    }
}

/** Why [argumentsOs] or [arguments] has no words to give. */
public sealed interface ArgumentsError : ResultError {
    /** The platform keeps them from everything but `main` (the JVM, Android), or has none (a browser page). */
    public data object Unsupported : ArgumentsError

    /**
     * The system refused for [cause], read from the error number [errno]: reading `/proc/self/cmdline`, WASI's
     * `args_get`, or the Win32 error `GetLastError` answers for `CommandLineToArgvW`. [SystemCause.Denied] is a `/proc`
     * the process may not read.
     */
    public data class Refused(val cause: SystemCause, val errno: Int) : ArgumentsError

    /** The argument at [index], counted from 0 after the program's name, is [word], which is not valid Unicode. */
    public data class NotText(val index: Int, val word: OsString) : ArgumentsError {
        override fun toString(): String = printed("NotText", "index" to index, "word" to word)
    }
}

internal expect fun argumentsHere(): Result<List<OsString>, ArgumentsError>

/**
 * The words of [block], each ended by a NUL as `/proc/self/cmdline` and WASI's `args_get` lay them out, without the
 * first, the program's name. Bytes after the last NUL are a word as well.
 */
internal fun argumentsOf(block: ByteArray): List<OsString> {
    val words = mutableListOf<OsString>()
    var start = 0
    for (index in block.indices) {
        if (block[index] != 0.toByte()) continue
        words += OsString.fromSystemBytes(block.copyOfRange(start, index))
        start = index + 1
    }
    if (start < block.size) words += OsString.fromSystemBytes(block.copyOfRange(start, block.size))
    return words.drop(1)
}
