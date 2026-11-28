package com.fromwau.kern.process.test

import com.fromwau.kern.process.ShutdownRequest
import com.fromwau.kern.process.ShutdownSource
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.onError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class Server(source: ShutdownSource) {
    var stopped = false
        private set

    init {
        source.onShutdownRequest { stopped = true }
            .onError { println("shutdown requests are not handled: $it") }
    }
}

private fun runJobs(source: ShutdownSource, jobs: List<() -> Unit>): Int {
    val stop = source.stopOnShutdownRequest().getOrNull() ?: return 0
    var done = 0
    for (job in jobs) {
        if (stop.requested) break
        job()
        done++
    }
    return done
}

class ReadmeSampleTest {
    @Test
    fun theQuickStartLoopStopsBeforeTheJobAfterAnInterrupt() {
        val source = FakeShutdownSource()

        val done = runJobs(source, listOf({ source.request(ShutdownRequest.Interrupt) }, {}))

        assertEquals(1, done)
        assertEquals(130, source.exitCode)
    }

    @Test
    fun aTerminateRequestStopsTheServer() {
        val source = FakeShutdownSource()
        val server = Server(source)

        source.request(ShutdownRequest.Terminate)

        assertTrue(server.stopped)
        assertEquals(143, source.exitCode)
    }
}
