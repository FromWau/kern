package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.text.decodeUtf8

/**
 * This program's arguments, without its own name, as Rust's `std::env::args().skip(1)` answers them: readable
 * anywhere, and on the targets where Kotlin hands `main(args)` nothing.
 *
 * ```kotlin
 * fun main(args: Array<String>) {
 *     val words = args.toList().ifEmpty { arguments().getOrElse { emptyList() } }
 * }
 * ```
 *
 * Linux and Android native read `/proc/self/cmdline`. Apple asks Foundation's `NSProcessInfo.arguments`, which
 * decodes them itself. Windows splits the Unicode `GetCommandLineW` with `CommandLineToArgvW`, so a word outside the
 * ANSI code page arrives whole. Node answers `process.argv` without its first two words, Node's path and the
 * script's, on JS and wasmJs.
 *
 * WASI answers `args_get` without its first word, the program's name. Kotlin's own Node.js loader for WASI passes
 * Node's whole `process.argv` as the WASI arguments, so under it the script's path comes first.
 *
 * A word that is not UTF-8 reads with one U+FFFD (`�`) for each bad sequence, and a lone surrogate on Windows becomes
 * U+FFFD too, on every target but Apple, where Foundation decodes it. The JVM and Android hand the arguments to `main`
 * alone, and a browser page has none: [ArgumentsError.Unsupported].
 */
public fun arguments(): Result<List<String>, ArgumentsError> = argumentsHere()

/** Why [arguments] has no words to give. */
public sealed interface ArgumentsError : ResultError {
    /** The platform keeps them from everything but `main` (the JVM, Android), or has none (a browser page). */
    public data object Unsupported : ArgumentsError

    /**
     * The system refused for [cause], read from the error number [errno]: reading `/proc/self/cmdline`, WASI's
     * `args_get`, or the Win32 error `GetLastError` answers for `CommandLineToArgvW`. [SystemCause.Denied] is a `/proc`
     * the process may not read.
     */
    public data class Refused(val cause: SystemCause, val errno: Int) : ArgumentsError
}

internal expect fun argumentsHere(): Result<List<String>, ArgumentsError>

/**
 * The words of [block], each ended by a NUL as `/proc/self/cmdline` and WASI's `args_get` lay them out, without the
 * first, the program's name. Bytes after the last NUL are a word as well.
 */
internal fun argumentsOf(block: ByteArray): List<String> {
    val words = mutableListOf<String>()
    var start = 0
    for (index in block.indices) {
        if (block[index] != 0.toByte()) continue
        words += block.decodeUtf8(start, index)
        start = index + 1
    }
    if (start < block.size) words += block.decodeUtf8(start, block.size)
    return words.drop(1)
}
