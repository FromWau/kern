package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.path.OsString
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG

/** [PosixCalls] through `java.lang.foreign`: what 64-bit Linux and macOS declare alike, by each one's own numbers. */
internal abstract class FfmPosixCalls : PosixCalls {
    protected val errnoState: Linker.Option = CapturedErrno.OPTION

    private val openat = libcHandle(
        "openat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
        Linker.Option.firstVariadicArg(3),
    )
    private val closeCall = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    private val readlinkat = libcHandle(
        "readlinkat",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val strerror = libcHandle("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT))

    final override val workingDirectory: Int = AT_FDCWD

    final override val noFollow: Int = OpenFlag.NOFOLLOW.bit

    final override val listOpen: Int = FOLDER_OPEN

    final override fun openAt(
        folder: Int,
        name: OsString,
        flags: Int,
        mode: Int,
    ): Int = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val path = cString(arena, name.encodedBytes())
        val opened = retryingInterrupted({ CapturedErrno.of(state) }) {
            (openat.invokeWithArguments(state, folder, path, flags, mode) as Int).toLong()
        }
        if (opened < 0) -CapturedErrno.of(state) else opened.toInt()
    }

    final override fun close(descriptor: Int) {
        val _ = closeCall.invokeWithArguments(descriptor) as Int
    }

    final override fun readLinkAt(
        folder: Int,
        name: OsString,
        room: Int,
    ): Answer<ByteArray> = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val buffer = arena.allocate(room.toLong())
        val link = cString(arena, name.encodedBytes())
        val length = readlinkat.invokeWithArguments(state, folder, link, buffer, buffer.byteSize()) as Long
        if (length < 0L) {
            Answer.Failed(CapturedErrno.of(state))
        } else {
            Answer.Given(buffer.asSlice(0, length).toArray(JAVA_BYTE))
        }
    }

    final override fun reason(errno: Int): String {
        val message = strerror.invokeWithArguments(errno) as MemorySegment
        return if (message == MemorySegment.NULL) "errno $errno" else message.reinterpret(Long.MAX_VALUE).getString(0)
    }
}
