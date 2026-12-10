@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.set
import kotlinx.io.files.Path
import platform.linux.SYS_getxattr
import platform.linux.SYS_listxattr
import platform.linux.SYS_removexattr
import platform.linux.SYS_setxattr
import platform.posix.ENOTSUP
import platform.posix.errno
import platform.posix.syscall

internal actual fun carriesAttributes(path: Path): Boolean = XattrStore(path.toString()).carriesAttributes()

internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = copyAttributes(XattrStore(from.toString()), XattrStore(to.toString()))

/** The attributes of the file at [path], through the xattr system calls. */
private class XattrStore(private val path: String) : AttributeStore {
    override fun names(): List<String>? = memScoped {
        val size = syscall(SYS_listxattr.toLong(), path.cstr.ptr, 0L, 0L)
        if (size < 0L) return@memScoped if (errno == ENOTSUP) emptyList() else null
        if (size == 0L) return@memScoped emptyList()
        val names = allocArray<ByteVar>(size)
        val read = syscall(SYS_listxattr.toLong(), path.cstr.ptr, names, size)
        if (read < 0L) return@memScoped null
        names
            .readBytes(read.toInt())
            .decodeToString()
            .split('\u0000')
            .filter { it.isNotEmpty() }
    }

    override fun value(name: String): ByteArray? = memScoped {
        val size = syscall(SYS_getxattr.toLong(), path.cstr.ptr, name.cstr.ptr, 0L, 0L)
        if (size < 0L) return@memScoped null
        if (size == 0L) return@memScoped ByteArray(0)
        val value = allocArray<ByteVar>(size)
        val read = syscall(SYS_getxattr.toLong(), path.cstr.ptr, name.cstr.ptr, value, size)
        if (read < 0L) null else value.readBytes(read.toInt())
    }

    override fun set(
        name: String,
        value: ByteArray,
    ): Boolean = memScoped {
        val bytes = allocArray<ByteVar>(value.size.coerceAtLeast(1))
        value.forEachIndexed { index, byte -> bytes[index] = byte }
        syscall(SYS_setxattr.toLong(), path.cstr.ptr, name.cstr.ptr, bytes, value.size.toLong(), 0L) == 0L
    }

    override fun remove(name: String): Boolean =
        memScoped { syscall(SYS_removexattr.toLong(), path.cstr.ptr, name.cstr.ptr) == 0L }
}
