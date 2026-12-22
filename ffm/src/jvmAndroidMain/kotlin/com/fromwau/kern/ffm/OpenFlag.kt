package com.fromwau.kern.ffm

import com.fromwau.kern.text.InternalKernApi

/** The `open` flags kern passes, whose values differ between ARM and every other Linux CPU for the last two. */
@InternalKernApi
public enum class OpenFlag(
    public val generic: Int,
    public val arm: Int,
) {
    RDONLY(0, 0),
    WRONLY(1, 1),
    RDWR(2, 2),
    CREAT(0x40, 0x40),
    EXCL(0x80, 0x80),
    NOCTTY(0x100, 0x100),
    TRUNC(0x200, 0x200),
    APPEND(0x400, 0x400),
    NONBLOCK(0x800, 0x800),
    CLOEXEC(0x80000, 0x80000),
    DIRECTORY(0x10000, 0x4000),
    NOFOLLOW(0x20000, 0x8000),
    PATH(0x200000, 0x200000),
    ;

    /** This flag's value on the CPU this process runs on. */
    public val bit: Int get() = if (onArm) arm else generic
}

// A JVM names 64-bit ARM aarch64; Android names 32-bit ARM armv7l or armv8l, whose flags are the same.
private val onArm: Boolean by lazy {
    val arch = System.getProperty("os.arch").orEmpty()
    arch == "aarch64" || arch.startsWith("arm")
}
