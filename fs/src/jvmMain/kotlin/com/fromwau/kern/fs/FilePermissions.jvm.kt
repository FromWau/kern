package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi

// The JVM runs fs on Linux alone, where the unix and posix views are always there.
internal actual fun permissionBits(path: Path): Int? = nioPermissionBits(path.toNio())

internal actual fun mayExecuteAt(path: Path): Boolean = nioMayExecute(path.toNio())

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
) {
    nioSetPermissions(path.toNio(), bits)
}

internal actual fun groupOf(path: Path): Int = nioGroupOf(path.toNio())

internal actual fun accessListOf(path: Path): AccessList? {
    val attributes = FfmFiles.calls().attributesOf(path)
    val name = OsString(ACCESS_LIST_ATTRIBUTE)
    val names = attributes.names() ?: return unreadAccessList
    if (name !in names) return null
    return attributes.value(name)?.let(::accessListOf) ?: unreadAccessList
}

internal actual fun setGroupOf(
    path: Path,
    group: Int,
): Unit = nioSetGroupOf(path.toNio(), group)

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = nioCopyGroup(from.toNio(), to.toNio())
