package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder? = NativeCalls.openFolder(path, followLast, toList) { folder, name, followFile, about ->
    openSourceAt(Opening(about, folder, name, followLinks = followFile))
}

/** Where the system says the folder open as [descriptor] is, or null where it does not. */
internal expect fun placeOfDescriptor(descriptor: Int): Path?

internal actual fun foldersPastLimitOrNull(): FolderOpener? = null
