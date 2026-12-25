package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.fromSystemBytes
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** While set, [reaching] takes every path as one the system refused for its length, so Linux runs [reachByFolders]. */
@OptIn(ExperimentalAtomicApi::class)
internal val testPathsRefused = AtomicBoolean(false)

/**
 * Whether [errno], from a call on the whole of [path], says that the system refused a path shorter than `PATH_MAX` as
 * too long. Apple's kernel puts a link's target before the names still to come and holds the two together to
 * `PATH_MAX`, 1024 bytes; Linux holds each to it alone, so there the answer stands.
 */
internal fun refusedForItsLinks(
    errno: Int,
    path: Path,
): Boolean = errno == Errno.ENAMETOOLONG.valueHere() && path.encodedBytes().size < PATH_MAX_BYTES

/**
 * What [call] answers for the whole of [path], read from the folder open as [from], or for what [reachByFolders] makes
 * of it where the system [refusedForItsLinks]: 0 or a descriptor, or the errno negated.
 */
@OptIn(ExperimentalAtomicApi::class)
internal fun PosixCalls.reaching(
    path: Path,
    followLast: Boolean,
    from: Int = workingDirectory,
    call: (folder: Int, name: OsString) -> Int,
): Int {
    if (!testPathsRefused.load()) {
        val answer = call(from, path.toOsString())
        if (answer >= 0 || !refusedForItsLinks(-answer, path)) return answer
    }
    return PosixHops(this).reachByFolders(path, followLast, from, call)
}

/** [reaching] for a [call] that gives more than a number. */
internal fun <T> PosixCalls.reachingFor(
    path: Path,
    followLast: Boolean,
    from: Int = workingDirectory,
    call: (folder: Int, name: OsString) -> Answer<T>,
): Answer<T> {
    var given: Answer.Given<T>? = null
    val answer = reaching(path, followLast, from) { folder, name ->
        when (val answered = call(folder, name)) {
            is Answer.Given -> 0.also { given = answered }
            is Answer.Failed -> -answered.errno
        }
    }
    return given ?: Answer.Failed(-answer)
}

/** [HopCalls] through [calls], a failure being its errno negated. */
internal class PosixHops(private val calls: PosixCalls) : HopCalls {
    override val workingDirectory: Int get() = calls.workingDirectory

    override fun openFolder(
        folder: Int,
        way: OsString,
    ): Int = calls.openAt(folder, way, calls.searchOpen)

    override fun readTarget(
        folder: Int,
        name: OsString,
    ): TargetRead = when (val read = calls.readLinkAt(folder, name, PATH_MAX_BYTES)) {
        is Answer.Failed ->
            if (read.errno == Errno.EINVAL.valueHere()) TargetRead.NoLink else TargetRead.Failed(-read.errno)
        is Answer.Given -> when {
            // As Apple's kernel answers for a link that holds nothing; Linux makes none.
            read.value.isEmpty() -> TargetRead.Failed(failed(Errno.ENOENT))
            // A target that fills the buffer may have been cut short.
            read.value.size >= PATH_MAX_BYTES -> TargetRead.Failed(failed(Errno.ENAMETOOLONG))
            else -> TargetRead.Target(OsString.fromSystemBytes(read.value))
        }
    }

    override fun close(folder: Int) = calls.close(folder)

    override fun looped(): Int = failed(Errno.ELOOP)

    private fun failed(reason: Errno): Int = -checkNotNull(reason.valueHere()) { "POSIX numbers $reason" }
}
