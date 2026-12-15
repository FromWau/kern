package com.fromwau.kern.fs

import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Instant

internal actual fun fileInfoAt(path: Path): FileInfo =
    nodeCall(path) { nodeFs.statSync(path.toNodeBuffer(), bigintStats) }.toFileInfo()

internal actual fun ownFileInfoAt(path: Path): FileInfo =
    nodeCall(path) { nodeFs.lstatSync(path.toNodeBuffer(), bigintStats) }.toFileInfo()

internal actual fun ownFileTypeAt(path: Path): FileType? = notFoundAsNull {
    nodeCall(path) { nodeFs.lstatSync(path.toNodeBuffer(), bigintStats) }.fileType()
}

@InternalKernApi
public actual fun setLastModified(
    path: Path,
    time: Instant,
): Unit = setModifiedAt(path, time)

internal fun NodeStats.toFileInfo(): FileInfo {
    val mode = mode.toLongBits().toInt()
    return FileInfo(
        type = fileTypeOfMode(mode),
        size = size.toLongBits(),
        modifiedAt = mtimeNs.asInstant(),
        changedAt = ctimeNs.asInstant(),
        permissions = Permissions(mode and PERMISSION_BITS),
        ownedByMe = effectiveUserId?.let { it == uid.toLongBits() },
        links = nlink.toLongBits().toInt(),
    )
}

internal fun NodeStats.fileKey(): FileKey = FileKey(device = dev.toLongBits(), inode = ino.toLongBits())

internal fun NodeStats.fileType(): FileType = fileTypeOfMode(mode.toLongBits().toInt())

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
