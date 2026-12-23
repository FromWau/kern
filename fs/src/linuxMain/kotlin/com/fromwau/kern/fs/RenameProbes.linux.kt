@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cName
import com.fromwau.kern.path.cPath
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.set
import platform.linux.SYS_fgetxattr
import platform.linux.SYS_getxattr
import platform.linux.SYS_listxattr
import platform.linux.SYS_removexattr
import platform.linux.SYS_setxattr
import platform.posix.ENODATA
import platform.posix.ENOTSUP
import platform.posix.errno
import platform.posix.syscall

internal actual fun carriesAttributes(path: Path): Boolean = XattrStore(path).carriesAttributes()

internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = copyAttributes(XattrStore(from), XattrStore(to))

/** The attributes of the file at [path], through the xattr system calls. */
private class XattrStore(private val path: Path) : AttributeStore {
    override fun names(): List<OsString>? = memScoped {
        val size = syscall(SYS_listxattr.toLong(), cPath(path), 0L, 0L)
        if (size < 0L) return@memScoped if (errno == ENOTSUP) emptyList() else null
        if (size == 0L) return@memScoped emptyList()
        val names = allocArray<ByteVar>(size)
        val read = syscall(SYS_listxattr.toLong(), cPath(path), names, size)
        if (read < 0L) return@memScoped null
        names.readBytes(read.toInt()).attributeNames()
    }

    override fun value(name: OsString): ByteArray? = memScoped {
        val size = syscall(SYS_getxattr.toLong(), cPath(path), cName(name), 0L, 0L)
        if (size < 0L) return@memScoped null
        if (size == 0L) return@memScoped ByteArray(0)
        val value = allocArray<ByteVar>(size)
        val read = syscall(SYS_getxattr.toLong(), cPath(path), cName(name), value, size)
        if (read < 0L) null else value.readBytes(read.toInt())
    }

    override fun set(
        name: OsString,
        value: ByteArray,
    ): Boolean = memScoped {
        val bytes = allocArray<ByteVar>(value.size.coerceAtLeast(1))
        value.forEachIndexed { index, byte -> bytes[index] = byte }
        syscall(SYS_setxattr.toLong(), cPath(path), cName(name), bytes, value.size.toLong(), 0L) == 0L
    }

    override fun remove(name: OsString): Boolean =
        memScoped { syscall(SYS_removexattr.toLong(), cPath(path), cName(name)) == 0L }
}

internal actual fun accessListOf(descriptor: Int): AccessList? = memScoped {
    val size = syscall(SYS_fgetxattr.toLong(), descriptor.toLong(), ACCESS_LIST_ATTRIBUTE.cstr, 0L, 0L)
    if (size < 0L) return@memScoped if (errno == ENODATA || errno == ENOTSUP) null else unreadAccessList
    val value = allocArray<ByteVar>(size.coerceAtLeast(1L))
    val read = syscall(SYS_fgetxattr.toLong(), descriptor.toLong(), ACCESS_LIST_ATTRIBUTE.cstr, value, size)
    if (read < 0L) unreadAccessList else accessListOf(value.readBytes(read.toInt()))
}
