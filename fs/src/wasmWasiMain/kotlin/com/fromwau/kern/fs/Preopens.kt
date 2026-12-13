@file:OptIn(UnsafeWasmMemoryApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.NativeUnavailable
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator
import kotlinx.io.files.Path

/**
 * A folder the host pre-opened at [fd] under [name], kept as wasi-libc keeps it: without leading `/`, `./` or a lone
 * `.`, so `/` and `.` both become the empty [prefix] that owns every path.
 */
internal class Preopen(val fd: Int, name: String) {
    val prefix: String = name.withoutLeadingDots()
}

/** A path as a preview1 call takes it: [relative] to the pre-opened folder at [fd], `.` for that folder itself. */
internal data class WasiPath(val fd: Int, val relative: String)

/**
 * The folders the host pre-opened, from fd 3 up to the first that answers `EBADF`, read once; reading it throws the
 * [OsCallFailure] of any other errno, and is tried again by the next read.
 */
internal val preopens: List<Preopen> by lazy { discoverPreopens() }

/**
 * Which of [preopens] owns [path], as wasi-libc decides: the longest prefix that matches whole names, a later preopen
 * winning a tie, a relative path read from `/`. Null when none owns it.
 */
internal fun resolveIn(
    preopens: List<Preopen>,
    path: Path,
): WasiPath? {
    val wanted = path.toString().fromRoot()
    var owner: Preopen? = null
    for (preopen in preopens.asReversed()) {
        val longer = owner == null || preopen.prefix.length > owner.prefix.length
        if (longer && preopen.owns(wanted)) owner = preopen
    }
    if (owner == null) return null
    val relative = wanted.substring(owner.prefix.length).trimStart('/')
    return WasiPath(owner.fd, relative.ifEmpty { "." })
}

/** Where this path is for a preview1 call, throwing `ENOENT`'s [OsCallFailure] when no preopen owns it. */
internal fun Path.wasiPath(): WasiPath = resolveIn(preopens, this) ?: throw wasiFailure(this, Errno.ENOENT.wasi)

/** [FileError.Unsupported] for [path] when the host pre-opened no folder at all, so no path can be reached. */
internal fun unsupportedFor(
    preopens: List<Preopen>,
    path: Path,
): FileError.Unsupported? = if (preopens.isEmpty()) FileError.Unsupported(path, NativeUnavailable.Wasi) else null

// wasi-libc's strip_prefixes, in libc-bottom-half/sources/preopens.c.
private fun String.withoutLeadingDots(): String {
    var rest = this
    while (true) {
        rest = when {
            rest.startsWith('/') -> rest.substring(1)
            rest.startsWith("./") -> rest.substring(2)
            rest == "." -> ""
            else -> return rest
        }
    }
}

// wasi-libc's make_absolute against its starting folder `/`, then the leading `/` __wasilibc_find_abspath drops.
private fun String.fromRoot(): String = if (this == ".") "" else removePrefix("./").trimStart('/')

// wasi-libc's prefix_matches: the prefix ends where a name of the path ends.
private fun Preopen.owns(path: String): Boolean {
    if (prefix.isEmpty()) return true
    if (!path.startsWith(prefix)) return false
    val end = prefix.trimEnd('/').length
    return end == path.length || path[end] == '/'
}

private fun discoverPreopens(): List<Preopen> = withScopedMemoryAllocator { allocator ->
    val found = mutableListOf<Preopen>()
    val prestat = allocator.allocate(PRESTAT_SIZE)
    var fd = FIRST_PREOPEN
    while (true) {
        val errno = fdPrestatGet(fd, prestat.address.toInt())
        if (errno == Errno.EBADF.wasi) break
        if (errno != SUCCESS) throw wasiFailure(Path("/"), errno)
        if (prestat.loadByte().toInt() == PREOPEN_TYPE_DIR) {
            val length = (prestat + 4).loadInt()
            val name = allocator.allocate(maxOf(length, 1))
            wasiCall(Path("/")) { fdPrestatDirName(fd, name.address.toInt(), length) }
            found += Preopen(fd, name.bytes(length).decodeToString())
        }
        fd++
    }
    found
}

// 0, 1 and 2 are standard input, output and error.
private const val FIRST_PREOPEN = 3

private const val PRESTAT_SIZE = 8

private const val PREOPEN_TYPE_DIR = 0
