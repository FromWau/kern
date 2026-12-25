@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import platform.posix.UTIME_OMIT
import platform.posix.stat
import platform.posix.timespec
import kotlin.time.Instant

internal actual fun stat.modifiedAt(): Instant = instantOf(st_mtimespec)

internal actual fun stat.changedAt(): Instant = instantOf(st_ctimespec)

// watchosArm64 has 32-bit pointers, and with them a 32-bit time_t.
private fun instantOf(time: timespec): Instant =
    Instant.fromEpochSeconds(time.tv_sec.convert<Long>(), time.tv_nsec.convert<Long>())

internal actual val OMIT_TIME: Long = UTIME_OMIT.toLong()
