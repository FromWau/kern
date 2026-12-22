package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/** A close made after another returned closes the sink again, however soon it comes. */
class RepeatedCloseThreadedTest {
    private val logger = testLogger()
    private val release = Gate()
    private val sink = Recorder()
    private val installed = logger.addOrFail(sink)

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    private fun assertClosesAgain(close: suspend () -> Any) = runBlocking {
        installed.afterCloseAnswered = { release.await() }
        assertEquals(Ok(Unit), logger.awaitClosed())

        val second = async(Dispatchers.Default) { close() }
        eventually { installed.isCloseAsked || second.isCompleted }
        release.open()

        assertEquals<Any>(Ok(Unit), second.await())
        assertEquals(2, sink.closes)
    }

    @Test
    fun `a close of the logger right after another closes the sink again`() = assertClosesAgain { logger.awaitClosed() }

    @Test
    fun `a close of the sink right after another closes it again`() = assertClosesAgain { installed.close() }
}
