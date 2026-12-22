@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.time

import com.fromwau.kern.env.SystemVariables
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.datetime.UtcOffset
import platform.posix.F_OK
import platform.posix.access
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.localtime_r
import platform.posix.readlink
import platform.posix.time_tVar
import platform.posix.tm
import platform.posix.tzset
import kotlin.time.Instant

/** This process's own settings. */
internal object SystemZoneSettings : PosixZoneSettings {
    override val tz: String? get() = SystemVariables.getOs("TZ")?.toString()

    override val tzdir: String? get() = SystemVariables.getOs("TZDIR")?.toString()

    override fun linkTarget(path: String): String? = memScoped {
        // The last byte stays 0, which readlink does not write.
        val target = allocArray<ByteVar>(MAX_PATH_BYTES + 1)
        val length = readlink(path, target, MAX_PATH_BYTES.convert())
        if (length > 0) target.toKString() else null
    }

    override fun exists(path: String): Boolean = access(path, F_OK) == 0

    override fun text(path: String): String? = memScoped {
        val file = fopen(path, "r") ?: return null
        try {
            // The last byte stays 0, which fread does not write.
            val text = allocArray<ByteVar>(MAX_TEXT_BYTES + 1)
            fread(text, 1.convert(), MAX_TEXT_BYTES.convert(), file)
            text.toKString()
        } finally {
            fclose(file)
        }
    }

    override fun offsetAt(instant: Instant): UtcOffset = memScoped {
        // localtime_r need not read TZ and the system's file again on its own.
        tzset()
        val seconds = alloc<time_tVar>().apply { value = instant.epochSeconds.convert() }
        val parts = alloc<tm>()
        // Fails only for a year a tm cannot hold.
        if (localtime_r(seconds.ptr, parts.ptr) == null) return UtcOffset.ZERO
        clockOffset(seconds = parts.tm_gmtoff.convert())
    }
}

private const val MAX_PATH_BYTES = 4096
private const val MAX_TEXT_BYTES = 4096
