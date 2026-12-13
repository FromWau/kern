package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Instant
import kotlinx.io.files.Path

// A host that pre-opened no folder leaves no path to reach; preopens that cannot be read are left to the call.
internal actual fun unsupportedHere(path: Path): FileError.Unsupported? = try {
    unsupportedFor(preopens, path)
} catch (_: OsCallFailure) {
    null
}

// Preview1 has no call to lock a file.
internal actual fun lockUnsupportedHere(path: Path): FileError.Unsupported? =
    FileError.Unsupported(path, NativeUnavailable.Wasi)

// kotlinx-io's WASI file system picks the first pre-opened ancestor, not the one wasi-libc picks, so it is not used.
internal actual val kotlinxFollowsLinks: Boolean = false

internal actual val typeBeforeOpen: Boolean = true

internal actual fun String.isUnencodablePath(): Boolean = false

internal actual val renameReplacesAtomically: Boolean = true

internal actual fun openAppendFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> = TODO("WASI: Task 6")

internal actual fun Throwable.platformCause(): SystemCause = SystemCause.Other

@InternalKernApi
public actual fun setLastModified(
    path: Path,
    time: Instant,
): Unit = TODO("WASI: Task 6")

internal actual fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): OsLock = TODO("WASI: Task 7")

@InternalKernApi
public actual fun fileKeyOrNull(path: Path): FileKey? = TODO("WASI: Task 6")

public actual fun currentProcessIdOrNull(): Long? = null

internal actual fun sleepMillis(millis: Long): Boolean = TODO("WASI: Task 7")

internal actual fun printToStandardError(text: String): Unit = TODO("WASI: Task 7")

internal actual fun isProcessRunning(pid: Long): Boolean = TODO("WASI: Task 7")

internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile = TODO("WASI: Task 6")

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = TODO("WASI: Task 6")

internal actual fun holdFolder(path: Path): HeldFolder = TODO("WASI: Task 5")

internal actual fun pinFolder(path: Path): FolderPin = TODO("WASI: Task 5")

internal actual fun openLevel(path: Path): Level = TODO("WASI: Task 5")

internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = TODO("WASI: Task 6")

internal actual fun fileIdentity(path: Path): FileIdentity? = TODO("WASI: Task 6")

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean = TODO("WASI: Task 6")

internal actual fun syncDirectory(directory: Path): Exception? = TODO("WASI: Task 6")

internal actual fun renameOver(
    from: Path,
    to: Path,
): Unit = TODO("WASI: Task 6")

internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename = TODO("WASI: Task 6")

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = TODO("WASI: Task 5")

internal actual fun isSymlink(path: Path): Boolean = typeOrNull(path, followLinks = false) == FileType.Symlink

internal actual fun readLinkText(path: Path): String = TODO("WASI: Task 5")

internal actual fun deleteLink(path: Path): Exception? = TODO("WASI: Task 5")

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = TODO("WASI: Task 5")

// Preview1 has no realpath call, and no link is resolved here.
internal actual fun realPath(path: Path): Path = path

@InternalKernApi
public actual fun Path.systemName(): String = toString()

internal actual fun openWalkFolder(real: Path): WalkHold = TODO("WASI: Task 5")
