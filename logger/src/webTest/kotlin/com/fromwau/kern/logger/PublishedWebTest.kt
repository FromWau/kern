package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class PublishedWebTest {
    @Test
    fun `many changes before anything else runs are shown by one task`() = runTest {
        val scope = CoroutineScope(SupervisorJob())
        val published = Published(0, scope)
        var seen = -1
        val collecting = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            published.collect { seen = it }
        }

        repeat(1_000) { published.update { it + 1 } }

        assertEquals(1, scope.coroutineContext.job.children.count())
        eventually { seen == 1_000 }
        collecting.cancel()
        scope.cancel()
    }
}
