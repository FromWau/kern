package com.fromwau.kern.fs

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.libcHandle
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

/**
 * Every C function fs calls on the JVM, on Linux and on macOS. A GraalVM native image refuses a call whose
 * [descriptor] and options `reachability-metadata.json` in this module's resources does not list.
 *
 * @property capturesErrno whether the handle takes a segment from [CapturedErrno.allocate] as its first argument.
 * @property firstVariadicArg the index of the first argument C declares as `...`, or null where it declares none.
 * @property takesWideInode whether macOS on Intel has the function for structs with a 64-bit inode by another name.
 */
internal enum class Downcall(
    private val symbol: String,
    val descriptor: FunctionDescriptor,
    val capturesErrno: Boolean = true,
    val firstVariadicArg: Int? = null,
    private val takesWideInode: Boolean = false,
) {
    // Linux and macOS alike.
    OPENAT("openat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT), firstVariadicArg = 3),
    CLOSE("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT)),
    READLINKAT("readlinkat", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG)),
    MKDIRAT("mkdirat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)),
    UNLINKAT("unlinkat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)),
    RENAMEAT("renameat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)),
    SYMLINKAT("symlinkat", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)),
    READ("read", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG)),
    PREAD("pread", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG)),
    WRITE("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG)),
    FTRUNCATE("ftruncate", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG)),
    FSYNC("fsync", FunctionDescriptor.of(JAVA_INT, JAVA_INT)),
    FCHMOD("fchmod", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT)),
    FUTIMENS("futimens", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS)),
    FCHOWN("fchown", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT)),
    FCHOWNAT("fchownat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT)),
    FACCESSAT("faccessat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT)),
    FCNTL("fcntl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT), firstVariadicArg = 2),
    FCNTL_INTO("fcntl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS), firstVariadicArg = 2),
    FCHMODAT("fchmodat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT)),
    UTIMENSAT("utimensat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT)),
    LINK("link", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)),
    REALPATH("realpath", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS)),
    STRERROR("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT), capturesErrno = false),

    // Linux.
    STATX("statx", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS)),
    LSEEK("lseek", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT)),

    // syscall reads each argument after the number as a long.
    GETDENTS64(
        "syscall",
        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG),
        firstVariadicArg = 1,
    ),
    RENAMEAT2(
        "syscall",
        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG),
        firstVariadicArg = 1,
    ),
    STATFS("statfs", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)),
    FSTATFS("fstatfs", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS)),
    FGETXATTR("fgetxattr", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG)),
    LISTXATTR("listxattr", FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG)),
    GETXATTR("getxattr", FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG), capturesErrno = false),
    SETXATTR(
        "setxattr",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, JAVA_INT),
        capturesErrno = false,
    ),
    REMOVEXATTR("removexattr", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), capturesErrno = false),

    // macOS.
    FSTAT("fstat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS), takesWideInode = true),
    FSTATAT("fstatat", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT), takesWideInode = true),
    DUP("dup", FunctionDescriptor.of(JAVA_INT, JAVA_INT)),
    FDOPENDIR("fdopendir", FunctionDescriptor.of(ADDRESS, JAVA_INT), takesWideInode = true),
    REWINDDIR("rewinddir", FunctionDescriptor.ofVoid(ADDRESS), capturesErrno = false, takesWideInode = true),
    CLOSEDIR("closedir", FunctionDescriptor.of(JAVA_INT, ADDRESS), capturesErrno = false),

    // readdir answers null both at the end and on a failure, which only an errno cleared before it tells apart, and
    // java.lang.foreign cannot clear one. readdir_r answers the errno itself.
    READDIR_R(
        "readdir_r",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
        capturesErrno = false,
        takesWideInode = true,
    ),
    RENAMEATX_NP("renameatx_np", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT)),
    GETEUID("geteuid", FunctionDescriptor.of(JAVA_INT), capturesErrno = false),
    ;

    /** The function's handle, throwing `NoSuchElementException` where this C library lacks it. */
    fun bind(): MethodHandle {
        val options = listOfNotNull(
            if (capturesErrno) CapturedErrno.OPTION else null,
            firstVariadicArg?.let { Linker.Option.firstVariadicArg(it) },
        )
        return libcHandle(if (takesWideInode) wideInode(symbol) else symbol, descriptor, *options.toTypedArray())
    }
}

/**
 * The symbol of [name] that takes structs with a 64-bit inode: on Intel the plain name is an older layout, which reads
 * as garbage; Apple chips have only the new one, by the plain name.
 */
private fun wideInode(name: String): String =
    if (System.getProperty("os.arch") == "aarch64") name else "$name\$INODE64"
