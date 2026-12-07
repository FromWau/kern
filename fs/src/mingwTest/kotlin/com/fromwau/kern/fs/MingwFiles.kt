package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.io.files.Path
import platform.windows.SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE
import platform.windows.SYMBOLIC_LINK_FLAG_DIRECTORY
import com.fromwau.kern.fs.win32.kern_fs_CreateSymbolicLinkW as CreateSymbolicLinkW

// Windows marks a link to a folder when it is made; a trailing separator is how the target says it names one.
@OptIn(ExperimentalForeignApi::class)
@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also {
    val folder = target.endsWith('/') || target.endsWith('\\')
    val unprivileged = SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE.convert<UInt>()
    val flags = unprivileged or if (folder) SYMBOLIC_LINK_FLAG_DIRECTORY.convert<UInt>() else 0u
    val made = CreateSymbolicLinkW(windowsName(), target.replace('/', '\\'), flags).toInt() != 0
    check(made) { "no link $this to $target" }
}
