package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.nativeUnavailableHere
import com.fromwau.kern.host.valueHere
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.fromSystemBytes


/** The libc calls fs makes itself on Linux, each capturing errno. */
internal class FfmFiles private constructor() {
    /** The calls fs shares with Kotlin/Native. */
    val posix = LinuxPosixCalls()

    private val errnoState = CapturedErrno.OPTION

    private val listxattr = libcHandle(
        "listxattr",
        FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val getxattr = libcHandle("getxattr", FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG))
    private val setxattr = libcHandle(
        "setxattr",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, JAVA_INT),
    )
    private val removexattr = libcHandle("removexattr", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))

    private fun MemorySegment.errno(): Int = CapturedErrno.of(this)

    /**
     * [name] opened in the folder open as [folder], or at [name] itself for [AT_FDCWD], a file the open makes getting
     * [mode]: the descriptor, or errno.
     */
    fun openAt(
        folder: Int,
        name: ByteArray,
        flags: Int,
        mode: Int = 0,
    ): Opened<Int> {
        val opened = posix.openAt(folder, OsString.fromSystemBytes(name), flags, mode)
        return if (opened >= 0) Opened.Fd(opened) else Opened.Failed(-opened)
    }

    /** Renames [from] to [to], replacing a file there: null once done, else why not. */
    fun rename(
        from: Path,
        to: Path,
    ): OsCallFailure? {
        val here = posix.workingDirectory
        return posix.failureOrNull(posix.renameAt(here, from.toOsString(), here, to.toOsString()), about = from)
    }

    /**
     * The process that holds the lock on the file at [path], a link there followed only with [followLinks], or null
     * where none is named or the file is not the one [key] tells. It opens and closes the file, which drops every lock
     * this process has on it.
     */
    fun lockHolder(
        path: Path,
        key: FileKey,
        followLinks: Boolean,
    ): Long? {
        val noFollow = if (followLinks) 0 else OpenFlag.NOFOLLOW.bit
        val flags = OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit or OpenFlag.NONBLOCK.bit or noFollow
        val fd = (openAt(AT_FDCWD, path.encodedBytes(), flags) as? Opened.Fd ?: return null).fd
        return try {
            if (keyOf(fd, path) == key) posix.lockHolder(fd) else null
        } catch (_: OsCallFailure) {
            null
        } finally {
            close(fd)
        }
    }

    fun close(fd: Int) = posix.close(fd)

    /** The extended attributes of the file at [path], through the xattr calls. */
    fun attributesOf(path: Path): AttributeStore = XattrStore(path.encodedBytes())

    private inner class XattrStore(private val path: ByteArray) : AttributeStore {
        override fun names(): List<OsString>? = Arena.ofConfined().use { arena ->
            val state = CapturedErrno.allocate(arena)
            val file = cString(arena, path)
            val size = listxattr.invokeWithArguments(state, file, MemorySegment.NULL, 0L) as Long
            if (size < 0L) return if (state.errno() == Errno.ENOTSUP.valueHere()) emptyList() else null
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

    /** What tells the file open as [fd] from any other, or throws why not; [about] names it in that. */
    fun keyOf(
        fd: Int,
        about: Path,
    ): FileKey = posix.statusOf(fd).orThrow(posix, about).key

    /** [errno] from a call on [about] as the failure fs types by its cause. */
    fun failure(
        errno: Int,
        about: Path,
    ): OsCallFailure = posix.failure(errno, about)

    /** The system's own words for [errno]. */
    fun reason(errno: Int): String = posix.reason(errno)

    companion object {
        private val made: Made by lazy { make() }

        /** Why there are no calls here, or null where there are. */
        val unavailable: NativeUnavailable? get() = (made as? Made.Refused)?.why

        /** The calls, or throws [NativeUnavailableFailure] for why there are none. */
        fun calls(): FfmFiles = when (val made = made) {
            is Made.Calls -> made.calls
            is Made.Refused -> throw NativeUnavailableFailure(made.why)
        }

        private fun make(): Made {
            nativeUnavailableHere?.let { return Made.Refused(it) }
            return try {
                Made.Calls(FfmFiles())
            } catch (_: NoSuchElementException) {
                // A symbol this C library lacks, as statx before glibc 2.28.
                Made.Refused(NativeUnavailable.OldLibc)
            } catch (_: Exception) {
                Made.Refused(NativeUnavailable.NativeAccessDenied)
            } catch (_: LinkageError) {
                Made.Refused(NativeUnavailable.NativeAccessDenied)
            }
        }
    }

    private sealed interface Made {
        class Calls(val calls: FfmFiles) : Made

        class Refused(val why: NativeUnavailable) : Made
    }
}
