@file:OptIn(UnsafeWasmMemoryApi::class, ExperimentalWasmInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.fromSystemBytes
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/**
 * A folder the host pre-opened at [fd] under [name], kept as wasi-libc keeps it: without leading `/`, `./` or a lone
 * `.`, so `/` and `.` both become the empty [prefix] that owns every path.
 */
internal class Preopen(val fd: Int, name: OsString) {
    val prefix: OsString = OsString.fromSystemBytes(name.encodedBytes().withoutLeadingDots())
}

/** A path as a preview1 call takes it: [relative] to the pre-opened folder at [fd], `.` for that folder itself. */
internal data class WasiPath(val fd: Int, val relative: OsString)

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
    val wanted = path.encodedBytes().fromRoot()
    var owner: Preopen? = null
    var ownerPrefix = ByteArray(0)
    for (preopen in preopens.asReversed()) {
        val prefix = preopen.prefix.encodedBytes()
        val longer = owner == null || prefix.size > ownerPrefix.size
        if (longer && wanted.isOwnedBy(prefix)) {
            owner = preopen
            ownerPrefix = prefix
        }
    }
    if (owner == null) return null
    val relative = wanted.copyOfRange(ownerPrefix.size, wanted.size).dropLeadingSlashes()
    return WasiPath(owner.fd, if (relative.isEmpty()) CURRENT_DIR else OsString.fromSystemBytes(relative))
}

/** Where this path is for a preview1 call, throwing `ENOENT`'s [OsCallFailure] when no preopen owns it. */
internal fun Path.wasiPath(): WasiPath = resolveIn(preopens, this) ?: throw wasiFailure(this, Errno.ENOENT.wasi)

/** [FileError.Unsupported] for [path] when the host pre-opened no folder at all, so no path can be reached. */
internal fun unsupportedFor(
    preopens: List<Preopen>,
    path: Path,
): FileError.Unsupported? = if (preopens.isEmpty()) FileError.Unsupported(path, NativeUnavailable.Wasi) else null

// wasi-libc's strip_prefixes, in libc-bottom-half/sources/preopens.c.
private fun ByteArray.withoutLeadingDots(): ByteArray {
    var start = 0
    while (true) {
        start += when {
            size > start && this[start] == SLASH -> 1
            size > start + 1 && this[start] == DOT && this[start + 1] == SLASH -> 2
            size == start + 1 && this[start] == DOT -> 1
            else -> return copyOfRange(start, size)
        }
    }
}

// wasi-libc's make_absolute against its starting folder `/`, then the leading `/` __wasilibc_find_abspath drops.
private fun ByteArray.fromRoot(): ByteArray = when {
    size == 1 && this[0] == DOT -> ByteArray(0)
    size >= 2 && this[0] == DOT && this[1] == SLASH -> copyOfRange(2, size).dropLeadingSlashes()
    else -> dropLeadingSlashes()
}

// wasi-libc's prefix_matches: the prefix ends where a name of the path ends.
private fun ByteArray.isOwnedBy(prefix: ByteArray): Boolean {
    if (prefix.isEmpty()) return true
    if (size < prefix.size || prefix.indices.any { this[it] != prefix[it] }) return false
    val end = prefix.dropTrailingSlashes().size
    return end == size || this[end] == SLASH
}

private fun ByteArray.dropLeadingSlashes(): ByteArray {
    val start = indexOfFirst { it != SLASH }
    return if (start < 0) ByteArray(0) else copyOfRange(start, size)
}

private fun ByteArray.dropTrailingSlashes(): ByteArray = copyOfRange(0, indexOfLast { it != SLASH } + 1)

private const val SLASH = '/'.code.toByte()

private const val DOT = '.'.code.toByte()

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
            found += Preopen(fd, OsString.fromSystemBytes(name.bytes(length)))
        }
        fd++
    }
    found
}

// 0, 1 and 2 are standard input, output and error.
private const val FIRST_PREOPEN = 3

private const val PRESTAT_SIZE = 8

private const val PREOPEN_TYPE_DIR = 0
