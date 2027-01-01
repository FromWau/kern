package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.Log
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordCrashTest {
    @Test
    fun `the report is saved and answered`() {
        val store = MemoryStore()

        val crash = recordCrash(store) { someReport() }

        assertTrue(crash.isSaved)
        assertEquals(someReport(), crash.report)
        assertEquals(someReport(), store.load())
    }

    @Test
    fun `the report is answered where the store refuses it or throws`() {
        val stores = listOf(
            MemoryStore(onSave = { false }),
            MemoryStore(onSave = { throw IllegalStateException("no disk") }),
            MemoryStore(onSave = { throw Error("no memory") }),
        )

        for (store in stores) {
            val crash = recordCrash(store) { someReport() }

            assertFalse(crash.isSaved)
            assertEquals(someReport(), crash.report)
        }
    }

    @Test
    fun `a bare report is saved where building the report throws`() {
        val store = MemoryStore()

        val crash = recordCrash(store) { throw Error("no memory") }

        assertTrue(crash.isSaved)
        assertEquals(store.load(), crash.report)
        assertTrue(crash.report.trace.contains("Error"), crash.report.trace)
    }

    @Test
    fun `a line logged just before the crash is in the report`() {
        val recentLog = RecentLog()
        val app = CrashApp(AppId("com", "fromwau", "echo"), ownPackage = "com.fromwau.echo", recentLog = recentLog)
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(recentLog)) }.assertSuccess()
        try {
            Log.tag("player").e { "last words" }

            val crash = recordCrash(MemoryStore()) { app.reportOf(IllegalStateException("no track")) }

            assertEquals("ERROR player: last words", crash.report.recentLog.lastOrNull())
        } finally {
            Log.configure { config -> config.copy(sinks = config.sinks.filter { it.sink !== recentLog }) }
                .assertSuccess()
        }
    }
}

/** Keeps one report, unless [onSave] answers false or throws. */
private class MemoryStore(private val onSave: () -> Boolean = { true }) : ReportStore {
    private var kept: CrashReport? = null

    override fun save(report: CrashReport): Boolean = onSave().also { if (it) kept = report }

    override fun load(): CrashReport? = kept

    override fun clear() {
        kept = null
    }
}
