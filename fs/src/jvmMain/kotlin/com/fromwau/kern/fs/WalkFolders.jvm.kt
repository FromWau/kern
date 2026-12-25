package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder? {
    val calls = FfmFiles.calls()
    return calls.posix.openFolder(path, followLast, toList) { folder, name, followFile, about ->
        calls.openSourceAt(folder, name.encodedBytes(), about, followFile, streams = false)
    }
}

internal actual fun foldersPastLimitOrNull(): FolderOpener? = null
