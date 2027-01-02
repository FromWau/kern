package com.fromwau.kern.crash.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.fromwau.kern.result.assertSuccess
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class CrashViewModelTest {
    private val crashedAt = Instant.parse("2027-01-01T22:10:04.512Z")
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = reportStore(context).assertSuccess()

    /** A context of an app that Android refuses to start. */
    private class Refusing(context: Context) : ContextWrapper(context) {
        var starts = 0

        override fun startActivity(intent: Intent) {
            starts++
            throw ActivityNotFoundException()
        }
    }

    @BeforeTest
    @AfterTest
    fun `no report is saved`() {
        val _ = File(context.noBackupFilesDir, REPORT_FOLDER).deleteRecursively()
    }

    @Test
    fun `Restart can be pressed again and the report stays where the app could not be started`() {
        val report = CrashReport("Test app", "Bug", "message", where = null, crashedAt, "the trace", emptyList())
        assertTrue(store.save(report))
        val refusing = Refusing(context)

        // On the main thread, and with no old process to wait for, restart is done when it returns.
        instrumentation.runOnMainSync {
            val crash = CrashViewModel(refusing, Intent())
            crash.restart()
            crash.restart()
        }

        assertEquals(2, refusing.starts)
        assertEquals(report, store.load())
    }

    @Test
    fun `a report handed over without a time or with a broken one is shown without it`() {
        val report = CrashReport("Test app", "Bug", "message", where = null, crashedAt, "the trace", emptyList())
        val broken = Intent()
        broken.putUnsavedReport(report)
        val _ = broken.putExtra("crashedAt", "yesterday")
        val missing = Intent()
        missing.putUnsavedReport(report.copy(crashedAt = null))

        for (intent in listOf(broken, missing)) {
            assertEquals(report.copy(crashedAt = null), intent.unsavedReportOrNull())
        }
    }

    /** A store on a disk with room for a short report only. */
    private class SmallStore : ReportStore {
        private var kept: CrashReport? = null

        override fun save(report: CrashReport): Boolean {
            if (report.trace.length > 100) return false
            kept = report
            return true
        }

        override fun load(): CrashReport? = kept

        override fun clear() {
            kept = null
        }
    }

    @Test
    fun `a refused Restart keeps the short report where the full one does not fit the disk`() {
        val full = CrashReport("Test app", "Bug", "message", null, crashedAt, "the trace".repeat(100), emptyList())
        val short = full.copy(trace = "short")
        val small = SmallStore()
        assertTrue(small.save(short))
        val refusing = Refusing(context)

        instrumentation.runOnMainSync {
            val intent = Intent()
            intent.putUnsavedReport(full)
            val crash = CrashViewModel(refusing, intent, small)
            assertEquals(full, crash.report)
            crash.restart()
        }

        assertEquals(1, refusing.starts)
        assertEquals(short, small.load())
    }
}
