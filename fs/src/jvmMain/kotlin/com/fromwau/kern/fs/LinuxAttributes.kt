package com.fromwau.kern.fs

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE

/** Linux's calls on a file's extended attributes. */
internal class LinuxAttributes {
    private val listxattr = Downcall.LISTXATTR.bind()
    private val getxattr = Downcall.GETXATTR.bind()
    private val setxattr = Downcall.SETXATTR.bind()
    private val removexattr = Downcall.REMOVEXATTR.bind()

    /** The extended attributes of the file at [path], through the xattr calls. */
    fun of(path: Path): AttributeStore = XattrStore(path.encodedBytes())

    private inner class XattrStore(private val path: ByteArray) : AttributeStore {
        override fun names(): List<OsString>? = Arena.ofConfined().use { arena ->
            val state = CapturedErrno.allocate(arena)
            val file = cString(arena, path)
            val size = listxattr.invokeWithArguments(state, file, MemorySegment.NULL, 0L) as Long
            if (size < 0L) return if (CapturedErrno.of(state) == Errno.ENOTSUP.valueHere()) emptyList() else null
            if (size == 0L) return emptyList()
            val names = arena.allocate(size)
            val read = listxattr.invokeWithArguments(state, file, names, size) as Long
            if (read < 0L) return null
            names
                .asSlice(0, read)
                .toArray(JAVA_BYTE)
                .attributeNames()
        }

        override fun value(name: OsString): ByteArray? = Arena.ofConfined().use { arena ->
            val file = cString(arena, path)
            val key = cString(arena, name.encodedBytes())
            val size = getxattr.invokeWithArguments(file, key, MemorySegment.NULL, 0L) as Long
            if (size < 0L) return null
            if (size == 0L) return ByteArray(0)
            val value = arena.allocate(size)
            val read = getxattr.invokeWithArguments(file, key, value, size) as Long
            if (read < 0L) null else value.asSlice(0, read).toArray(JAVA_BYTE)
        }

        override fun set(
            name: OsString,
            value: ByteArray,
        ): Boolean = Arena.ofConfined().use { arena ->
            val bytes = arena.allocate(value.size.coerceAtLeast(1).toLong()).copyFrom(MemorySegment.ofArray(value))
            val file = cString(arena, path)
            val key = cString(arena, name.encodedBytes())
            setxattr.invokeWithArguments(file, key, bytes, value.size.toLong(), 0) as Int == 0
        }

        override fun remove(name: OsString): Boolean = Arena.ofConfined().use { arena ->
            removexattr.invokeWithArguments(cString(arena, path), cString(arena, name.encodedBytes())) as Int == 0
        }
    }
}
