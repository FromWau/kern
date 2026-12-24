package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runTest

/** What a task that could not start fails with never costs the tasks after it anything. */
class TaskFailuresTest {
    private class Refusing(private val behind: CoroutineDispatcher = sinkDispatcher()) : CoroutineDispatcher() {
        val isRefusing = atomic(true)
        val refusals = atomic(0)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (isRefusing.value) {
                refusals.incrementAndGet()
                error("no thread")
            }
            behind.dispatch(context, block)
        }
    }

    private val reports = atomic(emptyList<String?>())
    private val failReport = atomic(false)
    private val ofScope = Refusing()
    private val scope = CoroutineScope(
        SupervisorJob() + ofScope + TaskFailures { failure ->
            if (failReport.value) throw IllegalArgumentException("no room")
            reports.value += failure.message
        },
    )

    @AfterTest
    fun cleanup() = scope.cancel()

    private suspend fun runTask() {
        var isRun = false
        scope.launchTask(sinkDispatcher()) { isRun = true }.join()
        assertEquals(true, isRun)
    }

    @Test
    fun `a task runs though the report of one that could not start throws`() = runTest {
        ofScope.isRefusing.value = false
        failReport.value = true
        val _ = assertFails { scope.launchTask(Refusing()) {} }

        runTask()
        eventually { scope.coroutineContext.job.children.none() }
        failReport.value = false
        runTask()

        eventually { reports.value == listOf<String?>("no room") }
    }

    @Test
    fun `a report that ended halfway leaves the thread of its task free for the next one`() {
        val here = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        }
        var isMarked: Boolean? = null
        try {
            isReporting = true
            val _ = scope.launchTask(here) {
                isMarked = isReporting
                isReporting = true
            }

            assertEquals(listOf<Boolean?>(false, false), listOf(isMarked, isReporting))
        } finally {
            isReporting = false
        }
    }

    @Test
    fun `a report that cannot start is tried once by each task and costs none of them`() = runTest {
        val _ = assertFails { scope.launchTask(Refusing()) {} }

        runTask()
        runTask()

        assertEquals(2, ofScope.refusals.value)
        ofScope.isRefusing.value = false
        runTask()
        eventually { reports.value == listOf<String?>("no thread") }
    }
}
