package com.fromwau.kern.fs

import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import java.io.File
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

// java.nio drops a trailing slash from a link target, which it takes only as a Path.
@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also {
    val made = ProcessBuilder("ln", "-s", "--", target, toString()).inheritIO().start()
    check(made.waitFor(30, TimeUnit.SECONDS) && made.exitValue() == 0) { "no link $this to $target" }
}

/** Takes away read and traverse permission, so nothing under [path] can be reached. */
internal fun shutOut(path: Path) {
    File(path.toString()).apply {
        setReadable(false)
        setExecutable(false)
    }
}

internal fun restore(path: Path) {
    File(path.toString()).apply {
        setReadable(true)
        setExecutable(true)
    }
}

/** Whether this runner can still look the path up, which root can whatever the permissions say. */
internal fun canLookUp(path: Path): Boolean = runCatching {
    Files.readAttributes(Paths.get(path.toString()), BasicFileAttributes::class.java)
}.isSuccess

/** Whether this runner can still read the directory, which root can whatever the permissions say. */
internal fun canList(path: Path): Boolean = File(path.toString()).list() != null

/** Makes this path a second name for [target]'s file. */
internal fun Path.rawHardLinkTo(target: Path): Path = also {
    Files.createLink(Paths.get(toString()), Paths.get(target.toString()))
}

/**
 * Makes a socket here, bound through a short link to its folder: a socket's address holds 104 bytes on macOS, fewer
 * than a path in its temp folder may take.
 */
internal fun Path.makeSocket(): Path = also {
    val short = Files.createTempDirectory(Paths.get("/tmp"), "kern")
    val folder = short.resolve("d")
    try {
        Files.createSymbolicLink(folder, Paths.get(folderOrDot().toString()))
        val address = UnixDomainSocketAddress.of(folder.resolve(checkNotNull(nameOrNull()).toString()))
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { it.bind(address) }
    } finally {
        Files.deleteIfExists(folder)
        Files.delete(short)
    }
}

/** The first block device in `/dev`, or null when this machine shows none or has no unix attributes to tell one by. */
internal fun firstBlockDevice(): Path? = File("/dev")
    .listFiles()
    ?.firstOrNull { device ->
        try {
            (Files.getAttribute(device.toPath(), "unix:mode") as Int) and 0xF000 == 0x6000
        } catch (_: Exception) {
            false
        }
    }
    ?.let { Path(it.path) }

/** Which file this name stands for, so a test can tell a file replaced by rename from one written in place. */
internal fun Path.inode(): Any = Files.getAttribute(Paths.get(toString()), "unix:ino")

/** A group this process's user belongs to besides its own, or null when it has only that one or `id` is missing. */
internal fun otherGroupOrNull(): Int? = runCatching {
    val own = ProcessBuilder("id", "-g")
        .start()
        .inputStream
        .bufferedReader()
        .readText()
        .trim()
    ProcessBuilder("id", "-G")
        .start()
        .inputStream
        .bufferedReader()
        .readText()
        .split(' ')
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() && it != own }
        ?.toInt()
}.getOrNull()

/** What the running C library says for [errno], so a test of kern's messages holds for glibc and musl alike. */
internal fun systemMessage(errno: Errno): String {
    val strerror = libcHandle("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT))
    val message = strerror.invokeWithArguments(checkNotNull(errno.valueHere())) as MemorySegment
    return message.reinterpret(Long.MAX_VALUE).getString(0)
}

internal actual val underWasi: Boolean = false

internal actual val readsAccess: Boolean = true
