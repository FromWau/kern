package com.fromwau.kern.logger

import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.time.Instant
import kotlinx.datetime.UtcOffset

class NullToStringJvmTest {
    @Test
    fun `a Java value whose toString returns null is written as null`() {
        val nameless = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Runnable::class.java)) { _, _, _ -> null }
        val fields = mapOf("a" to nameless, "b" to listOf(nameless))
        val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, "entry", fields)

        assertContains(entry.toTextLine({ UtcOffset.ZERO }), " a=null b=[null]")
        assertContains(entry.toJsonLine(), "\"a\":\"null\",\"b\":\"[null]\"")
    }
}
