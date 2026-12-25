@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.O_CLOEXEC
import platform.posix.O_DIRECTORY
import platform.posix.O_RDONLY

internal actual fun openLevel(path: Path): Level = NativeCalls.openLevel(path)

internal actual fun holdFolder(path: Path): HeldFolder = NativeCalls.holdFolder(path)

internal actual fun pinFolder(path: Path): FolderPin = NativeCalls.pinFolder(path)

/**
 * How a writer opens a folder to hold it or to reach the names in it: as Rust's `Dir::open_for_traversal` does, never
 * through a link at its name.
 */
internal expect val TRAVERSAL_OPEN: Int

/** The flags that open a folder only to look names up in it, which needs no read permission where the system allows. */
internal expect val SEARCH_OPEN: Int

/** Whether a folder opened with [TRAVERSAL_OPEN] can be listed and synced through that descriptor itself. */
internal expect val TRAVERSAL_READS: Boolean

/** How a folder held open is opened again to read it. */
internal val READABLE_OPEN = O_RDONLY or O_DIRECTORY or O_CLOEXEC

/** A new descriptor that reads the folder open as [folder], for one opened with [TRAVERSAL_OPEN] that does not. */
internal expect fun reopenReadable(folder: Int): Int

/** Renames [from] to [to] in the folder open as [folder] in one step that refuses a taken [to]: 0, or the errno. */
internal expect fun renameExclusiveAt(
    folder: Int,
    from: OsString,
    to: OsString,
): Int
