package com.fromwau.kern.ffm

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.text.InternalKernApi

/** The `open` flags kern passes that both Linux and macOS have. ARM Linux numbers the last two its own way. */
@InternalKernApi
public enum class OpenFlag(
    public val generic: Int,
    public val arm: Int,
    public val macos: Int,
) {
    RDONLY(0, 0, 0),
    WRONLY(1, 1, 1),
    RDWR(2, 2, 2),
    CREAT(0x40, 0x40, 0x200),
    EXCL(0x80, 0x80, 0x800),
    NOCTTY(0x100, 0x100, 0x20000),
    TRUNC(0x200, 0x200, 0x400),
    APPEND(0x400, 0x400, 0x8),
    NONBLOCK(0x800, 0x800, 0x4),
    CLOEXEC(0x80000, 0x80000, 0x1000000),
    DIRECTORY(0x10000, 0x4000, 0x100000),
    NOFOLLOW(0x20000, 0x8000, 0x100),
    ;

    /** This flag's value on the system and CPU this process runs on. */
    public val bit: Int
        get() = when {
            hostOs is HostOs.Apple -> macos
            onArm -> arm
            else -> generic
        }
}

// A JVM names 64-bit ARM aarch64; Android names 32-bit ARM armv7l or armv8l, whose flags are the same.
private val onArm: Boolean by lazy {
    val arch = System.getProperty("os.arch").orEmpty()
    arch == "aarch64" || arch.startsWith("arm")
}
