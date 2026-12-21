package com.fromwau.kern.socket

import com.fromwau.kern.fs.readSymlink
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.test.support.io
import kotlinx.io.files.SystemFileSystem

/** A pipe's two ends: what is written into [writeEnd] comes out of [readEnd]. */
internal data class Pipe(val readEnd: OwnedFd, val writeEnd: OwnedFd)

internal expect fun pipe(): Pipe

internal expect fun OwnedFd.writeAll(bytes: ByteArray)

/** Reads [count] bytes, waiting for them. */
internal expect fun OwnedFd.readExactly(count: Int): ByteArray

/** What descriptor [number] of this process is open on, as `/proc/self/fd` names it, or null where it is not open. */
internal fun openFileOf(number: Int): String? = Path("/proc/self/fd/$number").readSymlink().getOrNull()?.toString()

/** Whether descriptor [number] is closed in a program this process executes. */
internal expect fun isCloseOnExec(number: Int): Boolean

/** How many of the shared poller's threads run now. */
internal expect fun pollerThreads(): Int

/** How many descriptors of this process are open on [file], which tells a copy received from one closed. */
internal fun descriptorsOpenOn(file: String): Int = SystemFileSystem
    .list(Path("/proc/self/fd").io)
    .count { openFileOf(it.name.toInt()) == file }

/** What each socket, epoll and eventfd descriptor of this process is open on, sorted. */
internal fun socketDescriptors(): List<String> = SystemFileSystem
    .list(Path("/proc/self/fd").io)
    .mapNotNull { openFileOf(it.name.toInt()) }
    .filter { it.startsWith("socket:") || it == "anon_inode:[eventpoll]" || it == "anon_inode:[eventfd]" }
    .sorted()
