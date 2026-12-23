package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import com.fromwau.kern.path.Path
import kotlin.test.fail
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

/** Makes [path] a junction to the folder [target], as `mklink /J` does, which needs no privilege. */
internal fun makeJunction(
    path: Path,
    target: Path,
): Path {
    createDirectoriesRaw(path)
    val print = target.windowsName().removePrefix(VERBATIM_PREFIX)
    setReparsePoint(path, junctionData(substitute = "\\??\\$print", print = print))
    return path
}

/** Gives [path], a file or folder, the reparse point [data], a REPARSE_DATA_BUFFER. */
internal fun setReparsePoint(
    path: Path,
    data: ByteArray,
) {
    setReparseData(path, data)?.let { fail("making $path a reparse point failed: $it") }
}

/** The REPARSE_DATA_BUFFER of a junction holding [substitute] and [print], each followed by a NUL. */
private fun junctionData(
    substitute: String,
    print: String,
): ByteArray {
    val nul = Char(0)
    val names = "$substitute$nul$print$nul".flatMap { listOf(it.code.toByte(), (it.code shr 8).toByte()) }
    val bytes = mutableListOf<Byte>()
    fun short(value: Int) {
        bytes += value.toByte()
        bytes += (value shr 8).toByte()
    }
    short(MOUNT_POINT_TAG.toInt())
    short((MOUNT_POINT_TAG shr 16).toInt())
    short(MOUNT_POINT_FIELDS_BYTES + names.size)
    short(0)
    short(0)
    short(substitute.length * 2)
    short((substitute.length + 1) * 2)
    short(print.length * 2)
    return (bytes + names).toByteArray()
}

/** The REPARSE_DATA_BUFFER of a WSL symlink, a name surrogate that is neither a symlink nor a junction. */
internal fun wslSymlinkData(): ByteArray {
    val tag = LX_SYMLINK_TAG.toInt()
    val target = "folder".encodeToByteArray()
    val header = listOf(tag, tag shr 8, tag shr 16, tag shr 24, 4 + target.size, 0, 0, 0)
    return (header + listOf(2, 0, 0, 0)).map { it.toByte() }.toByteArray() + target
}

private const val LX_SYMLINK_TAG = 0xA000_001Du
private const val MOUNT_POINT_TAG = 0xA000_0003u
private const val MOUNT_POINT_FIELDS_BYTES = 8

internal actual val underWasi: Boolean = false

internal actual val readsAccess: Boolean = false
