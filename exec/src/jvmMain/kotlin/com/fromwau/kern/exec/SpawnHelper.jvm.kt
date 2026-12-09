package com.fromwau.kern.exec

import com.fromwau.kern.ffm.FcntlCommand
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.Permissions
import com.fromwau.kern.fs.privateWriter
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.io.files.Path as IoPath

/** Where in the jar kern's spawn helper for x86_64 Linux lies. */
internal const val SPAWN_HELPER_RESOURCE = "kern/exec/linux-x86_64/spawn-helper"

// <sys/mman.h> and <fcntl.h> on Linux.
private const val MFD_CLOEXEC = 1
private const val MFD_ALLOW_SEALING = 2
private const val MFD_EXEC = 0x10
private const val F_SEAL_SEAL = 1L
private const val F_SEAL_SHRINK = 2L
private const val F_SEAL_GROW = 4L
private const val F_SEAL_WRITE = 8L

/**
 * kern's spawn helper as a close-on-exec descriptor [fd] above [HELPER_SOCKET] holding its bytes, started through
 * `/proc/self/fd`: a sealed memfd, or the helper [file] in the cache folder it was opened from.
 */
internal data class SpawnHelperFd(
    val fd: Int,
    val file: Path?,
) {
    fun close() = closeFd(fd)
}

/**
 * kern's spawn helper [helper] in a sealed memfd, or where [memfd] is false or the system makes no executable memfd, as
 * [spawnHelperIn] opens it from the folder [cache] answers.
 */
internal fun spawnHelperFor(
    cache: () -> Result<Path, ExecError.Unsupported>,
    helper: ByteArray?,
    memfd: Boolean = true,
): Result<SpawnHelperFd, ExecError.Unsupported> {
    helper ?: return Err(noHelper)
    if (memfd) sealedMemfd(helper)?.let { return Ok(SpawnHelperFd(it, file = null)) }
    return when (val folder = cache()) {
        is Ok -> spawnHelperIn(folder.value, helper)
        is Err -> folder
    }
}

/**
 * [helper] copied into a memfd sealed against any change, or null where the system makes no executable one, as under
 * `vm.memfd_noexec = 2` or without `memfd_create`.
 */
private fun sealedMemfd(helper: ByteArray): Int? = Arena.ofConfined().use { arena ->
    val create = Libc.memfdCreate ?: return null
    val state = arena.allocate(Libc.stateLayout)
    val name = cString(arena, "kern-spawn-helper")
    val flags = MFD_CLOEXEC or MFD_ALLOW_SEALING
    var made = create.invokeWithArguments(state, name, flags or MFD_EXEC) as Int
    // Before Linux 6.3 MFD_EXEC is unknown, and every memfd is executable.
    if (made < 0 && Libc.errno(state) == Errno.EINVAL.linux) {
        made = create.invokeWithArguments(state, name, flags) as Int
    }
    if (made < 0) return null
    val fd = aboveHelperSocket(made, state).takeIf { it >= 0 } ?: return null
    val bytes = arena.allocate(helper.size.toLong()).copyFrom(MemorySegment.ofArray(helper))
    var written = 0L
    while (written < helper.size) {
        val wrote = Libc.write.invokeWithArguments(state, fd, bytes.asSlice(written), helper.size - written) as Long
        when {
            wrote > 0 -> written += wrote
            wrote < 0 && Libc.errno(state) == Errno.EINTR.linux -> continue
            else -> {
                closeFd(fd)
                return null
            }
        }
    }
    val seals = F_SEAL_WRITE or F_SEAL_GROW or F_SEAL_SHRINK or F_SEAL_SEAL
    if (Libc.fcntl.invokeWithArguments(state, fd, FcntlCommand.ADD_SEALS.code, seals) as Int != 0) {
        closeFd(fd)
        return null
    }
    fd
}

/**
 * kern's spawn helper [helper] written to [cache]'s kern/exec folder for this user, its name holding its content's
 * hash, and opened, or why it cannot be used: no helper in the jar, a folder that is not this user's alone, a folder
 * it cannot be written to, or a file of that name that holds something else.
 */
internal fun spawnHelperIn(
    cache: Path,
    helper: ByteArray?,
): Result<SpawnHelperFd, ExecError.Unsupported> {
    helper ?: return Err(noHelper)
    val hash = sha256(helper)
    val folder = cache.resolve("kern").resolve("exec")
    val name = "spawn-helper-${hash.take(HASH_PREFIX_CHARS)}"
    // Each level is its own private writer, since a writer judges only its root.
    val exec = IoPath(cache.toString())
        .privateWriter()
        .flatMap { it.privateWriter("kern") }
        .flatMap { it.privateWriter("exec") }
        .getOrElse { return Err(unusableFolder(it, folder)) }
    val stored = when (val there = exec.info(name)) {
        is Ok -> null
        is Err -> if (there.error is FileError.NotFound) exec.writeBytesWith(name, helper, OWNER_READ_RUN) else there
    }
    if (stored is Err) return Err(unusableFolder(stored.error, folder))
    val file = Path.of(exec.root.toString(), name)
    val opened = when (val answer = openHelper(file)) {
        is Ok -> answer.value
        is Err -> {
            val errno = answer.error.errno
            return Err(unusable(HelperProblem.NotStored, file, SystemCause.ofErrno(errno), errno))
        }
    }
    // Another process of this user may have put something else there; only the helper's own bytes run.
    if (opened.second == hash) return Ok(SpawnHelperFd(opened.first, file))
    closeFd(opened.first)
    return Err(unusable(HelperProblem.ForeignContent, file))
}

/**
 * [HelperProblem.FolderUntrusted] naming the folder fs refused for [error], or else [HelperProblem.NotStored] naming
 * [folder] with the cause fs gave.
 */
private fun unusableFolder(
    error: FileError,
    folder: Path,
): ExecError.Unsupported.HelperUnusable = when (error) {
    is FileError.Refused -> unusable(HelperProblem.FolderUntrusted, Path.of(error.path.toString()))
    else -> unusable(HelperProblem.NotStored, folder, error.systemCause())
}

/** What the system said behind this error, where fs carries it; something else in the way is AlreadyExists. */
private fun FileError.systemCause(): SystemCause = when (this) {
    is FileError.Inaccessible -> cause
    is FileError.WriteFailed -> cause
    is FileError.RestoreFailed -> cause
    is FileError.NotFound -> SystemCause.NotFound
    is FileError.NotADirectory, is FileError.NotRegularFile, is FileError.AlreadyExists -> SystemCause.AlreadyExists
    else -> SystemCause.Other
}

/** [ExecError.Unsupported.HelperUnusable] for [why] at [path], with what the system said where it was asked. */
internal fun unusable(
    why: HelperProblem,
    path: Path? = null,
    cause: SystemCause? = null,
    errno: Int? = null,
): ExecError.Unsupported.HelperUnusable =
    ExecError.Unsupported.HelperUnusable(why, path?.let { IoPath(it.toString()) }, cause, errno)

/** The [errno] of a call that failed. */
private class CallFailed(val errno: Int) : ResultError

/** [file] opened close-on-exec above [HELPER_SOCKET] with the hash of the bytes read from that descriptor. */
private fun openHelper(file: Path): Result<Pair<Int, String>, CallFailed> = Arena.ofConfined().use { arena ->
    val state = arena.allocate(Libc.stateLayout)
    val flags = OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit
    val opened = Libc.open.invokeWithArguments(state, cString(arena, file.toString()), flags, 0) as Int
    if (opened < 0) return Err(CallFailed(Libc.errno(state)))
    val fd = aboveHelperSocket(opened, state)
    if (fd < 0) return Err(CallFailed(Libc.errno(state)))
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = arena.allocate(HASH_READ_BYTES)
    var read: Long
    do {
        read = Libc.read.invokeWithArguments(state, fd, buffer, HASH_READ_BYTES) as Long
        if (read > 0) digest.update(buffer.asSlice(0, read).toArray(JAVA_BYTE))
        val errno = if (read < 0) Libc.errno(state) else 0
        if (read < 0 && errno != Errno.EINTR.linux) {
            closeFd(fd)
            return Err(CallFailed(errno))
        }
    } while (read != 0L)
    Ok(fd to digest.digest().hex())
}

/**
 * [fd], or a close-on-exec copy of it above [HELPER_SOCKET] with [fd] closed, so the start's moves never touch it; -1
 * with the copy's errno left in [state] when it failed.
 */
private fun aboveHelperSocket(fd: Int, state: MemorySegment): Int {
    if (fd > HELPER_SOCKET) return fd
    val copy = Libc.duplicate(state, fd, HELPER_SOCKET + 1L)
    // close captures no state, so the copy's errno stays.
    closeFd(fd)
    return copy
}

private val noHelper = unusable(HelperProblem.MissingFromJar)

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

// No write bit: the file is never changed in place, and a new kern version writes its own beside it.
private val OWNER_READ_RUN = Permissions(0b101_000_000)

private const val HASH_READ_BYTES = 64L * 1024

// Enough of the hash to tell two kern versions' helpers apart in one folder.
private const val HASH_PREFIX_CHARS = 16

/** The helper [make] answers, kept for this process's life once it is made; a failure is not kept. */
internal class SpawnHelperCache(
    private val make: () -> Result<SpawnHelperFd, ExecError.Unsupported>,
) {
    private val made = AtomicReference<SpawnHelperFd?>(null)

    fun get(): Result<SpawnHelperFd, ExecError.Unsupported> {
        made.get()?.let { return Ok(it) }
        val answer = make()
        if (answer !is Ok) return answer
        val kept = made.compareAndExchange(null, answer.value) ?: return answer
        // Another thread made one first; keeping both would hold a descriptor for nothing.
        answer.value.close()
        return Ok(kept)
    }
}
