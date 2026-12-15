package com.fromwau.kern.fs

import android.os.Build
import android.system.Os
import android.system.StructStat
import android.system.StructTimespec
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.Path
import java.nio.file.NoSuchFileException
import kotlin.time.Instant

internal actual fun fileInfoAt(path: Path): FileInfo = fileInfoOf(path, followLinks = true)

internal actual fun ownFileInfoAt(path: Path): FileInfo = fileInfoOf(path, followLinks = false)

/** [fileInfoAt] of [path], a link at it followed when [followLinks], throwing why it could not be read. */
private fun fileInfoOf(
    path: Path,
    followLinks: Boolean,
): FileInfo = byOsOrNio(
    path,
    os = { text -> osCall(path) { if (followLinks) Os.stat(text) else Os.lstat(text) }.toFileInfo() },
    nio = { nioFileInfo(it, followLinks) },
)

/** This status as [FileInfo]; below API 27 its times count whole seconds. */
internal fun StructStat.toFileInfo(): FileInfo = FileInfo(
    type = fileTypeOfMode(st_mode),
    size = st_size,
    modifiedAt = timeOf({ st_mtim }, st_mtime),
    changedAt = timeOf({ st_ctim }, st_ctime),
    permissions = Permissions(st_mode and PERMISSION_BITS),
    ownedByMe = st_uid.toUInt().toLong() == effectiveUserId,
    links = st_nlink.toInt(),
)

internal actual fun ownFileTypeAt(path: Path): FileType? = byOsOrNio(
    path,
    os = { text -> notFoundAsNull { fileTypeOfMode(osCall(path) { Os.lstat(text) }.st_mode) } },
    nio = { nio ->
        try {
            nioFileInfo(nio, followLinks = false).type
        } catch (_: NoSuchFileException) {
            null
        }
    },
)

// StructStat has the nanoseconds from API 27 on; reading the field below it fails.
private fun timeOf(
    precise: () -> StructTimespec,
    seconds: Long,
): Instant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
    precise().let { Instant.fromEpochSeconds(it.tv_sec, it.tv_nsec) }
} else {
    Instant.fromEpochSeconds(seconds)
}
