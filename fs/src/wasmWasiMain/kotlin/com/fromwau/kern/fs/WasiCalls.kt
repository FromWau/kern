@file:OptIn(UnsafeWasmMemoryApi::class, ExperimentalWasmInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import kotlin.time.Instant
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/** The errno a preview1 call answers when it succeeded. */
internal const val SUCCESS = 0

/** The [OsCallFailure] for the [errno] a preview1 call on [path] answered. */
internal fun wasiFailure(
    path: Path,
    errno: Int,
): OsCallFailure {
    val meant = when {
        // Node's WASI layer, uvwasi, has no EILSEQ and answers ENOSYS for it, as when APFS refuses a name not in UTF-8.
        errno == Errno.ENOSYS.wasi && path.toStringOrNull() == null -> Errno.EILSEQ.wasi
        linksGoRoundAfter(path, errno) -> Errno.ELOOP.wasi
        else -> errno
    }
    return OsCallFailure(SystemCause.ofErrno(meant), path, Errno.hereOrNull(errno)?.name ?: "errno $errno", meant)
}

internal actual fun Throwable.platformCause(): SystemCause =
    if (this is NativeUnavailableFailure) SystemCause.Unsupported else SystemCause.Other

/** Runs [call], one preview1 call on [path], throwing its [wasiFailure] when it answers an errno. */
internal inline fun wasiCall(
    path: Path,
    call: () -> Int,
) {
    val errno = call()
    if (errno != SUCCESS) throw wasiFailure(path, errno)
}

/**
 * Opens [path] with `path_open`, a symlink at its last name followed when [follow], and answers the open fd; [rights]
 * are asked both for it and for what is opened through it. Links the runtime will not follow are read by kern, as
 * [withLinksFollowed] says.
 */
internal fun openAt(
    path: Path,
    oflags: Int,
    rights: Long,
    fdflags: Int,
    follow: Boolean,
): Int = withLinksFollowed(path, follow) { opened, following ->
    openIn(opened.wasiPath(), oflags, rights, fdflags, following, opened)
}

/** [openAt] of [at], a name below a folder fd, its failure naming [path]. */
internal fun openIn(
    at: WasiPath,
    oflags: Int,
    rights: Long,
    fdflags: Int,
    follow: Boolean,
    path: Path,
): Int = withScopedMemoryAllocator { allocator ->
    val name = allocator.units(at.relative)
    val opened = allocator.allocate(Int.SIZE_BYTES)
    wasiCall(path) {
        pathOpen(
            fd = at.fd,
            lookupFlags = LookupFlag.following(follow),
            path = name.address,
            pathLength = name.length,
            openFlags = oflags,
            rightsBase = rights,
            rightsInheriting = rights,
            fdFlags = fdflags,
            opened = opened.address.toInt(),
        )
    }
    opened.loadInt()
}

/**
 * Runs [call], one preview1 call that names [this] as a folder fd, a name pointer and a name length, its last name not
 * followed; links on the way the runtime will not follow are read by kern, as [withLinksFollowed] says.
 */
internal inline fun Path.callAt(call: (fd: Int, name: Int, length: Int) -> Int) {
    withLinksFollowed(this, follow = false) { path, _ ->
        val at = path.wasiPath()
        withScopedMemoryAllocator { allocator ->
            val name = allocator.units(at.relative)
            wasiCall(path) { call(at.fd, name.address, name.length) }
        }
    }
}

/** Closes [fd], opened on [path]. */
internal fun closeFd(
    fd: Int,
    path: Path,
): Unit = wasiCall(path) { fdClose(fd) }

/**
 * The `filestat` of [path], a symlink at its last name followed when [follow]; links the runtime will not follow are
 * read by kern, as [withLinksFollowed] says.
 */
internal fun statAt(
    path: Path,
    follow: Boolean,
): WasiStat = withLinksFollowed(path, follow) { looked, following ->
    val at = looked.wasiPath()
    withScopedMemoryAllocator { allocator ->
        val name = allocator.units(at.relative)
        val stat = allocator.allocate(FILESTAT_SIZE)
        wasiCall(looked) {
            pathFilestatGet(at.fd, LookupFlag.following(following), name.address, name.length, stat.address.toInt())
        }
        stat.filestat()
    }
}

/** The `filestat` of the file open at [fd], opened on [path]. */
internal fun statOf(
    fd: Int,
    path: Path,
): WasiStat = withScopedMemoryAllocator { allocator ->
    val stat = allocator.allocate(FILESTAT_SIZE)
    wasiCall(path) { fdFilestatGet(fd, stat.address.toInt()) }
    stat.filestat()
}

/**
 * A preview1 `filestat`: device [dev], inode [ino], [filetype] as [WasiFileType] numbers it, [nlink] links, [size]
 * bytes, and the access, modification and change times in nanoseconds since the epoch, unsigned.
 */
internal data class WasiStat(
    val dev: Long,
    val ino: Long,
    val filetype: Int,
    val nlink: Long,
    val size: Long,
    val atim: Long,
    val mtim: Long,
    val ctim: Long,
)

/** What kern says is there; preview1 holds no permission bits and no owner, so both are null. */
internal fun WasiStat.toFileInfo(): FileInfo = FileInfo(
    type = fileType(),
    size = size,
    modifiedAt = mtim.asInstant(),
    changedAt = ctim.asInstant(),
    permissions = null,
    ownedByMe = null,
    links = nlink.toInt(),
)

internal fun WasiStat.fileType(): FileType = WasiFileType.fromOrNull(filetype)?.fileType ?: FileType.Other

internal fun WasiStat.fileKey(): FileKey = FileKey(device = dev, inode = ino)

// Unsigned, so a time past 2262 is not read as one before 1970.
private fun Long.asInstant(): Instant {
    val nanos = toULong()
    return Instant.fromEpochSeconds(
        (nanos / NANOS_PER_SECOND).toLong(),
        (nanos % NANOS_PER_SECOND).toInt(),
    )
}

private const val NANOS_PER_SECOND = 1_000_000_000uL
