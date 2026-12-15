package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.fromwau.kern.path.Path

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = byOsOrNio(
    path,
    followLast = false,
    os = { text ->
        try {
            Os.mkdir(text, mode)
            FolderMade.Made
        } catch (e: ErrnoException) {
            FolderMade.Refused(alreadyExists = e.errno == OsConstants.EEXIST, e.typed(path))
        }
    },
    nio = { nioCreateFolder(it, mode) },
)
