package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Instant
import kotlinx.io.files.Path

internal actual fun unsupportedHere(path: Path): FileError.Unsupported? =
    FileError.Unsupported(path, NativeUnavailable.Wasi)

// The lock is taken as every other call is made, so unsupportedHere answers for it too.
internal actual fun lockUnsupportedHere(path: Path): FileError.Unsupported? = null

/** What every call behind [unsupportedHere] does on WASI, where kern makes no file calls. */
private fun noFiles(): Nothing = throw NativeUnavailableFailure(NativeUnavailable.Wasi)

// Read before the gate, so they hold an answer or calls rather than refusing outright.
internal actual val kotlinxFollowsLinks: Boolean = false

internal actual val typeBeforeOpen: Boolean = true

internal actual fun String.isUnencodablePath(): Boolean = false

internal actual val renameReplacesAtomically: Boolean = true

internal actual val fileCalls: FileCalls = object : FileCalls {
    override fun list(folder: Path): Collection<Path> = noFiles()

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ): Unit = noFiles()

    override fun move(
        from: Path,
        to: Path,
    ): Unit = noFiles()
}

internal actual fun openAppendFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> = noFiles()

internal actual fun Throwable.platformCause(): SystemCause = SystemCause.Other

internal actual fun fileInfoAt(path: Path): FileInfo = noFiles()

internal actual fun ownFileInfoAt(path: Path): FileInfo = noFiles()

internal actual fun ownFileTypeAt(path: Path): FileType? = noFiles()

@InternalKernApi
public actual fun setLastModified(
    path: Path,
    time: Instant,
): Unit = noFiles()

internal actual fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): OsLock = noFiles()

@InternalKernApi
public actual fun fileKeyOrNull(path: Path): FileKey? = null

public actual fun currentProcessIdOrNull(): Long? = null

internal actual fun sleepMillis(millis: Long): Boolean = noFiles()

internal actual fun printToStandardError(text: String): Unit = noFiles()

internal actual fun isProcessRunning(pid: Long): Boolean = noFiles()

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource = noFiles()

internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink = noFiles()

internal actual fun checkWritable(path: Path): Unit = noFiles()

internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile = noFiles()

internal actual fun mayExecuteAt(path: Path): Boolean = noFiles()

internal actual fun permissionBits(path: Path): Int? = noFiles()

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
): Unit = noFiles()

internal actual fun restrictToOwner(path: Path): Unit = noFiles()

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = noFiles()

internal actual fun whyNotDeleted(
    path: Path,
    failure: Exception,
): Exception? = noFiles()

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = noFiles()

internal actual fun holdFolder(path: Path): HeldFolder = noFiles()

internal actual fun pinFolder(path: Path): FolderPin = noFiles()

internal actual fun openLevel(path: Path): Level = noFiles()

internal actual fun probePath(path: Path): PathProbe = noFiles()

internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = noFiles()

internal actual fun fileIdentity(path: Path): FileIdentity? = noFiles()

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean = noFiles()

internal actual fun syncDirectory(directory: Path): Exception? = noFiles()

internal actual fun renameOver(
    from: Path,
    to: Path,
): Unit = noFiles()

internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename = noFiles()

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = noFiles()

internal actual fun isSymlink(path: Path): Boolean = noFiles()

internal actual fun readLinkText(path: Path): String = noFiles()

internal actual fun deleteLink(path: Path): Exception? = noFiles()

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = noFiles()

internal actual fun realPath(path: Path): Path = noFiles()

@InternalKernApi
public actual fun Path.systemName(): String = toString()

internal actual fun openWalkFolder(real: Path): WalkHold = noFiles()
