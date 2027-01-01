package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.Log
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordCrashTest {
    @Test
    fun `the report is saved and answered`() {
        val store = MemoryStore()

        val crash = someApp().recordCrash(store, IllegalStateException("no track"))

        assertTrue(crash.isSaved)
        assertEquals("no track", crash.report.message)
        assertEquals(store.load(), crash.report)
    }

    @Test
    fun `the report is answered where the store refuses it or throws`() {
        val stores = listOf(
            MemoryStore(onSave = { false }),
            MemoryStore(onSave = { throw IllegalStateException("no disk") }),
            MemoryStore(onSave = { throw Error("no memory") }),
        )

        for (store in stores) {
            val crash = someApp().recordCrash(store, type = { "Error" }) { someReport() }

            assertFalse(crash.isSaved)
            assertEquals(someReport(), crash.report)
        }
    }

    @Test
    fun `a report too large for the store is answered and a bare one is saved`() {
        val large = someReport(message = "long".repeat(1_000))
        val isSmall = { report: CrashReport -> report.message.orEmpty().length < 1_000 }
        val stores = listOf(
            MemoryStore(onSave = isSmall),
            MemoryStore(onSave = { isSmall(it) || throw Error("no memory") }),
        )

        for (store in stores) {
            val crash = someApp().recordCrash(store, type = { "no.Track" }) { large }

            assertTrue(crash.isSaved)
            assertEquals(large, crash.report)
            assertEquals("echo", store.load()?.app)
            assertEquals("no.Track", store.load()?.type)
        }
    }

    @Test
    fun `a bare report the store refuses is not saved again`() {
        var saves = 0
        val store = MemoryStore(
            onSave = {
                saves++
                false
            },
        )

        val crash = someApp().recordCrash(store, type = { "no.Track" }) { throw Error("no memory") }

        assertFalse(crash.isSaved)
        assertEquals(1, saves)
    }

    @Test
    fun `a report that cannot be built still names the app and the type of the crash`() {
        val store = MemoryStore()

        val crash = someApp().recordCrash(store, type = { "no.Track" }) { throw Error("no memory") }

        assertTrue(crash.isSaved)
        assertEquals(store.load(), crash.report)
        assertEquals("echo", crash.report.app)
        assertEquals("no.Track", crash.report.type)
    }

    @Test
    fun `a type that cannot be read costs nothing else`() {
        val noType: () -> String = { throw Error("no memory") }

        val built = someApp().recordCrash(MemoryStore(), noType) { someReport() }
        val bare = someApp().recordCrash(MemoryStore(), noType) { throw Error("no memory") }

        assertEquals(someReport(), built.report)
        assertTrue(bare.isSaved)
        assertEquals("echo", bare.report.app)
    }

    @Test
    fun `a line logged just before the crash is in the report`() {
        val recentLog = RecentLog()
        withSink(recentLog) {
            Log.tag("player").e { "last words" }

            val crash = someApp(recentLog).recordCrash(MemoryStore(), IllegalStateException("no track"))

            assertEquals("ERROR   player - last words", crash.report.recentLog.lastOrNull()?.withoutTime())
        }
    }
}

/** Keeps one report, unless [onSave] answers false or throws. */
private class MemoryStore(private val onSave: (CrashReport) -> Boolean = { true }) : ReportStore {
    private var kept: CrashReport? = null

    override fun save(report: CrashReport): Boolean = onSave(report).also { if (it) kept = report }

    override fun load(): CrashReport? = kept

    override fun clear() {
        kept = null
    }
}
