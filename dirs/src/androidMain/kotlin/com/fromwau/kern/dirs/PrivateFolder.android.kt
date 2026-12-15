package com.fromwau.kern.dirs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toJavaPathOrNull
import java.io.IOException
import java.nio.file.Files

internal actual fun folderStatusOrNull(path: Path): FolderStatus? {
    val text = path.toStringOrNull() ?: return folderStatusByNioOrNull(path)
    return try {
        val info = Os.stat(text)
        FolderStatus(OsConstants.S_ISDIR(info.st_mode), ownerId = info.st_uid.toUInt().toLong(), mode = info.st_mode)
    } catch (_: ErrnoException) {
        null
    }
}

// Os.stat reaches a name only by its text, java.nio by its bytes.
private fun folderStatusByNioOrNull(path: Path): FolderStatus? = try {
    val folder = path.toJavaPathOrNull() ?: return null
    val status = Files.readAttributes(folder, "unix:mode,uid")
    val mode = status["mode"] as Int
    FolderStatus(OsConstants.S_ISDIR(mode), ownerId = (status["uid"] as Int).toUInt().toLong(), mode = mode)
} catch (_: IOException) {
    null
} catch (_: UnsupportedOperationException) {
    null
}
