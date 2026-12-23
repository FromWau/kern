@file:OptIn(UnsafeWasmMemoryApi::class, ExperimentalWasmInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import kotlin.time.Instant
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

internal actual fun fileInfoAt(path: Path): FileInfo = statAt(path, follow = true).toFileInfo()

internal actual fun ownFileInfoAt(path: Path): FileInfo = statAt(path, follow = false).toFileInfo()

internal actual fun ownFileTypeAt(path: Path): FileType? = notFoundAsNull { statAt(path, follow = false).fileType() }

internal actual fun probePath(path: Path): PathProbe = probeByInfo { fileInfoAt(path) }

internal actual fun writeLastModified(
    path: Path,
    time: Instant,
) {
    val nanos = time.preview1Nanos(path)
    withLinksFollowed(path, follow = true) { set, following ->
        val at = set.wasiPath()
        withScopedMemoryAllocator { allocator ->
            val name = allocator.units(at.relative)
            wasiCall(set) {
                pathFilestatSetTimes(
                    fd = at.fd,
                    lookupFlags = LookupFlag.following(following),
                    path = name.address,
                    pathLength = name.length,
                    accessed = 0L,
                    modified = nanos,
                    fstFlags = FstFlag.MTIM.bit,
                )
            }
        }
    }
}

/** Sets the modification time of the file open at [fd], opened on [path], to [time]. */
internal fun setModifiedTimeOf(
    fd: Int,
    path: Path,
    time: Instant,
) {
    val nanos = time.preview1Nanos(path)
    wasiCall(path) { fdFilestatSetTimes(fd, 0L, nanos, FstFlag.MTIM.bit) }
}

/** [this] as the unsigned nanoseconds since the epoch preview1 takes; a time it cannot hold is invalid input. */
internal fun Instant.preview1Nanos(path: Path): Long {
    if (epochSeconds !in 0..MAX_EPOCH_SECONDS) {
        throw OsCallFailure(SystemCause.InvalidInput, path, "$this is not a time preview1 holds", Errno.EINVAL.wasi)
    }
    return epochSeconds * NANOS_PER_SECOND + nanosecondsOfSecond
}

private const val NANOS_PER_SECOND = 1_000_000_000L

// The seconds that still fit the 64 unsigned bits of nanoseconds, kept in a signed Long.
private const val MAX_EPOCH_SECONDS = Long.MAX_VALUE / NANOS_PER_SECOND - 1

internal actual val changedAtIsChangeTime: Boolean = false
