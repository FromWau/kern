package com.fromwau.kern.fs

/** The `open` flags fs passes, whose values differ between ARM and every other Linux CPU for the last two. */
internal enum class OpenFlag(
    val generic: Int,
    val arm: Int,
) {
    RDONLY(0, 0),
    NONBLOCK(0x800, 0x800),
    CLOEXEC(0x80000, 0x80000),
    DIRECTORY(0x10000, 0x4000),
    NOFOLLOW(0x20000, 0x8000),
    ;

    val bit: Int get() = if (onArm) arm else generic
}

// A JVM names 64-bit ARM aarch64; Android names 32-bit ARM armv7l or armv8l, whose flags are the same.
private val onArm: Boolean by lazy {
    val arch = System.getProperty("os.arch").orEmpty()
    arch == "aarch64" || arch.startsWith("arm")
}
