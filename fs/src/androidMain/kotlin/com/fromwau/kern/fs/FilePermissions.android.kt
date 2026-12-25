package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi

internal actual fun permissionBits(path: Path): Int? = byOsOrNio(
    path,
    followLast = true,
    os = { text -> osCall(path) { Os.stat(text).st_mode } and PERMISSION_BITS },
    nio = ::nioPermissionBits,
)

// Os.access answers a refusal as an ErrnoException rather than false.
internal actual fun mayExecuteAt(path: Path): Boolean = byOsOrNio(
    path,
    followLast = true,
    os = { text ->
        try {
            Os.access(text, OsConstants.X_OK)
        } catch (_: ErrnoException) {
            false
        }
    },
    nio = ::nioMayExecute,
)

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
) {
    byOsOrNio(
        path,
        followLast = true,
        os = { text -> osCall(path) { Os.chmod(text, bits) } },
        nio = { nioSetPermissions(it, bits) },
    )
}

/** The number of the group of what [path] reaches, following symlinks; throws when it cannot be read. */
internal fun groupOf(path: Path): Int = byOsOrNio(
    path,
    followLast = true,
    os = { text -> osCall(path) { Os.stat(text).st_gid } },
    nio = ::nioGroupOf,
)

/** The Linux access control list of what [path] reaches, following symlinks, or null for none. */
internal fun accessListOf(path: Path): AccessList? {
    val text = path.toStringOrNull() ?: return unreadAccessList
    return try {
        accessListOf(Os.getxattr(text, ACCESS_LIST_ATTRIBUTE))
    } catch (e: ErrnoException) {
        if (e.errno == OsConstants.ENODATA || e.errno == OsConstants.ENOTSUP || e.errno == OsConstants.EOPNOTSUPP) {
            null
        } else {
            unreadAccessList
        }
    }
}

/** Hands what [path] reaches, following symlinks, to [group], throwing why it could not. */
internal fun setGroupOf(
    path: Path,
    group: Int,
): Unit = byOsOrNio(
    path,
    followLast = true,
    os = { text -> osCall(path) { Os.chown(text, -1, group) } },
    nio = { nioSetGroupOf(it, group) },
)

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean {
    val fromText = from.toStringOrNull()
    val toText = to.toStringOrNull()
    if (fromText == null || toText == null) return nioCopyGroup(from.toNio(), to.toNio())
    return try {
        val group = Os.stat(fromText).st_gid
        if (Os.stat(toText).st_gid != group) Os.chown(toText, -1, group)
        true
    } catch (_: ErrnoException) {
        false
    }
}

/** Runs the system call [block] on [path], throwing its failure typed by the `errno` it set. */
internal inline fun <T> osCall(
    path: Path,
    block: () -> T,
): T = try {
    block()
} catch (e: ErrnoException) {
    throw e.typed(path)
}

internal fun ErrnoException.typed(path: Path): OsCallFailure =
    OsCallFailure(SystemCause.ofErrno(errno), path, message ?: "errno $errno", errno)
