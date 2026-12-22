package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

class BoundFieldsThreadedTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `an entry gets its fields while another thread runs a fields block`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        val entered = Gate()
        val release = Gate()
        val slow = logger.tag("slow").fields {
            entered.open()
            release.await()
            mapOf("from" to "slow")
        }
        val quick = logger.tag("quick").fields { mapOf("from" to "quick") }

        val slowCall = async(Dispatchers.Default) { slow.i { "slow" } }
        entered.await()
        quick.i { "quick" }
        release.open()
        slowCall.await()
        val _ = logger.awaitFlushed()

        assertEquals(listOf<Any?>("quick", "slow"), sink.received.map { it.fields["from"] })
    }
}
