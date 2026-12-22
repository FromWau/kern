@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import kotlin.time.Instant

internal actual fun fileInfoAt(path: Path): FileInfo =
    nodeLookup(path) { nodeFs.statSync(path.toNodeBuffer(), bigintStats) }.toFileInfo()

internal actual fun ownFileInfoAt(path: Path): FileInfo =
    nodeLookup(path) { nodeFs.lstatSync(path.toNodeBuffer(), bigintStats) }.toFileInfo()

internal actual fun ownFileTypeAt(path: Path): FileType? = notFoundAsNull {
    nodeLookup(path) { nodeFs.lstatSync(path.toNodeBuffer(), bigintStats) }.fileType()
}

internal actual val linkAboveRootRefused: Boolean = hostOs == HostOs.Windows

/** [nodeCall] for a lookup of [path], whose not-found is [withLinkFailureOn] this host. */
private inline fun <T> nodeLookup(
    path: Path,
    call: () -> T,
): T = try {
    nodeCall(path, call)
} catch (e: OsCallFailure) {
    throw e.withLinkFailureOn(hostOs)
}

/**
 * This failure of a lookup, or on a Windows [os] for a not-found the cause [windowsLinkFailure] finds: libuv answers
 * ENOENT there for links that go round, as its stat treats a missing name as final, and for a link above the root,
 * which Windows refuses with `ERROR_INVALID_REPARSE_DATA`. A lookup that succeeds reads no link.
 */
internal fun OsCallFailure.withLinkFailureOn(os: HostOs): OsCallFailure {
    if (os != HostOs.Windows || ioCause != SystemCause.NotFound) return this
    val cause = path.windowsLinkFailure() ?: return this
    return OsCallFailure(cause, path, words, errno, this)
}

internal actual fun writeLastModified(
    path: Path,
    time: Instant,
): Unit = setModifiedAt(path, time)

/** What these stats describe, with no permissions on a Windows [os], where Node makes them up. */
internal fun NodeStats.toFileInfo(os: HostOs = hostOs): FileInfo {
    val mode = mode.toLongBits().toInt()
    return FileInfo(
        type = fileTypeOfMode(mode),
        size = size.toLongBits(),
        modifiedAt = mtimeNs.asInstant(),
        changedAt = ctimeNs.asInstant(),
        permissions = if (os == HostOs.Windows) null else Permissions(permissionBits()),
        ownedByMe = effectiveUserId?.let { it == uid.toLongBits() },
        links = nlink.toLongBits().toInt(),
    )
}

internal fun NodeStats.fileKey(): FileKey = FileKey(device = dev.toLongBits(), inode = ino.toLongBits())

internal fun NodeStats.fileType(): FileType = fileTypeOfMode(mode.toLongBits().toInt())

/** The permission bits of the mode, which Node makes up from the read-only attribute on Windows. */
internal fun NodeStats.permissionBits(): Int = mode.toLongBits().toInt() and PERMISSION_BITS

/**
 * Seconds since the epoch as the one double Node's `utimes` takes, which is exact to about 240 nanoseconds in this
 * century, so a time set is read back within that, not to the nanosecond.
 */
internal fun Instant.asSeconds(): Double =
    epochSeconds.toDouble() + nanosecondsOfSecond / NANOS_PER_SECOND.toDouble()

private const val NANOS_PER_SECOND = 1_000_000_000L

// Split in JavaScript, since nanoseconds since the epoch overflow a Long outside the years 1677 to 2262.
private fun JsBigInt.asInstant(): Instant =
    Instant.fromEpochSeconds(wholeSeconds(this).toLongBits(), nanosOfSecond(this))

private fun wholeSeconds(nanos: JsBigInt): JsBigInt =
    js("(nanos - (((nanos % BigInt(1000000000)) + BigInt(1000000000)) % BigInt(1000000000))) / BigInt(1000000000)")

private fun nanosOfSecond(nanos: JsBigInt): Int =
    js("Number(((nanos % BigInt(1000000000)) + BigInt(1000000000)) % BigInt(1000000000))")

internal actual val changedAtIsChangeTime: Boolean = true
