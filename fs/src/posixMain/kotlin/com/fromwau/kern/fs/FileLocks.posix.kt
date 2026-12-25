@file:OptIn(UnsafeNumber::class)

package com.fromwau.kern.fs

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import com.fromwau.kern.path.Path
import platform.posix.EINTR
import platform.posix.errno
import platform.posix.nanosleep
import platform.posix.timespec

internal actual fun tryOsLock(
    lockFile: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): OsLock = NativeCalls.opening(lockFile, target).tryLock(permissions, newMode)

public actual fun fileKeyOrNull(path: Path): FileKey? = NativeCalls.lookUp(path, followLinks = true).orNull()?.key

internal actual fun fileKeyAt(path: Path): FileKey? = NativeCalls.statusOf(path, followLinks = true).key

// nanosleep leaves the time still to sleep when a signal cuts it short, so the pause goes on for just that long.
@OptIn(ExperimentalForeignApi::class)
internal actual fun sleepMillis(millis: Long): Boolean = memScoped {
    val asked = alloc<timespec>()
    val left = alloc<timespec>()
    millis.milliseconds.toComponents { seconds, nanoseconds ->
        asked.tv_sec = seconds.convert()
        asked.tv_nsec = nanoseconds.convert()
    }
    while (nanosleep(asked.ptr, left.ptr) != 0 && errno == EINTR) {
        asked.tv_sec = left.tv_sec
        asked.tv_nsec = left.tv_nsec
    }
    true
}
