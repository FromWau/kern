package com.fromwau.kern.fs

import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.system.StructTimespec
import kotlinx.io.files.Path
import kotlin.time.Instant

// Os.geteuid answers the uid_t's bits as a signed Int.
public actual fun currentUserId(): Long? = Os.geteuid().toUInt().toLong()

internal actual fun fileInfoAt(path: Path): FileInfo = fileInfoOf(path, followLinks = true)

internal actual fun ownFileInfoAt(path: Path): FileInfo = fileInfoOf(path, followLinks = false)

/** [fileInfoAt] of [path], a link at it followed when [followLinks], throwing why it could not be read. */
private fun fileInfoOf(
    path: Path,
    followLinks: Boolean,
): FileInfo = osCall(path) { if (followLinks) Os.stat(path.toString()) else Os.lstat(path.toString()) }.toFileInfo()

/** This status as [FileInfo]; below API 27 its times count whole seconds. */
internal fun StructStat.toFileInfo(): FileInfo = FileInfo(
    type = fileTypeOfMode(st_mode),
    size = st_size,
    modifiedAt = timeOf({ st_mtim }, st_mtime),
    changedAt = timeOf({ st_ctim }, st_ctime),
    permissions = Permissions(st_mode and PERMISSION_BITS),
    ownedByMe = st_uid == Os.geteuid(),
    links = st_nlink.toInt(),
)

internal actual fun ownFileTypeAt(path: Path): FileType? = try {
    fileTypeOfMode(Os.lstat(path.toString()).st_mode)
} catch (e: ErrnoException) {
    if (e.errno == OsConstants.ENOENT || e.errno == OsConstants.ENOTDIR) null else throw e.typed(path)
}

// StructStat has the nanoseconds from API 27 on; reading the field below it fails.
private fun timeOf(
    precise: () -> StructTimespec,
    seconds: Long,
): Instant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
    precise().let { Instant.fromEpochSeconds(it.tv_sec, it.tv_nsec) }
} else {
    Instant.fromEpochSeconds(seconds)
}
