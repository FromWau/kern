@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.time

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.F_OK
import platform.posix.access
import platform.posix.getenv
import platform.posix.localtime
import platform.posix.putenv
import platform.posix.setenv
import platform.posix.time_tVar
import platform.posix.tzset
import platform.posix.unsetenv

class CLibraryAgreementTest {
    private fun withTz(
        tz: String?,
        block: () -> Unit,
    ) {
        val previous = getenv("TZ")?.toKString()
        setTz(tz)
        try {
            block()
        } finally {
            setTz(previous)
        }
    }

    private fun setTz(tz: String?) {
        if (tz == null) unsetenv("TZ") else setenv("TZ", tz, 1)
        tzset()
    }

    private fun localtimeOffsetSeconds(at: Instant): Long = memScoped {
        val seconds = alloc<time_tVar>().apply { value = at.epochSeconds }
        checkNotNull(localtime(seconds.ptr)).pointed.tm_gmtoff
    }

    @Test
    fun `the current zone has the offset of localtime under any TZ`() {
        val database = getenv("TZDIR")?.toKString()?.ifEmpty { null } ?: "/usr/share/zoneinfo"
        val named = listOf(null, "Asia/Tokyo", ":America/New_York", "$database/Asia/Kolkata")
        // Without tzdata the C library runs a named zone at UTC, where currentTimeZone answers the zone.
        val hasTzdata = access("$database/Asia/Tokyo", F_OK) == 0
        val settings = (if (hasTzdata) named else emptyList()) + listOf(
            "",
            "UTC",
            "UTC0",
            "EST5EDT,M3.2.0,M11.1.0",
            "<-03>3",
            "GMT+3",
            "CET-1CEST",
            "Foo/Bar",
            "europe/vienna",
        )
        settings.forEach { tz ->
            withTz(tz) {
                val now = Clock.System.now()
                val offset = currentTimeZone().zone.offsetAt(now)
                assertEquals(localtimeOffsetSeconds(now), offset.totalSeconds.toLong(), "TZ=$tz")
            }
        }
    }

    @Test
    fun `a TZ that is no text or very long gives the offset of localtime`() {
        // 0xFF is in no UTF-8 text.
        val noText = "TZ=Asia/".encodeToByteArray() + byteArrayOf(0xFF.toByte(), 0)
        val entry = nativeHeap.allocArrayOf(noText)
        withTz(null) {
            // Not setenv, which takes a Kotlin String: putenv keeps the bytes, in this memory, until TZ is set again.
            check(putenv(entry) == 0)
            assertOffsetOfLocaltime(unknownName = "Asia/\uFFFD")
        }
        nativeHeap.free(entry)

        val long = "x/".repeat(50_000)
        withTz(long) { assertOffsetOfLocaltime(unknownName = long) }
    }

    private fun assertOffsetOfLocaltime(unknownName: String) {
        val offset = clockOffset(localtimeOffsetSeconds(Clock.System.now()).toInt())
        assertEquals(offsetOnly(offset, unknownName), currentTimeZone())
    }
}
