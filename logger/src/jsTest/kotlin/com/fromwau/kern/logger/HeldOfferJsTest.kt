package com.fromwau.kern.logger

import com.fromwau.kern.result.errorOrNull
import kotlin.js.js
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

/**
 * A held entry whose offer to one of several sinks breaks off, as the engine may refuse that call alone. Not on a stack
 * that is full: each offer needs as much of it as the one before. JS alone, where a method can be replaced.
 */
class HeldOfferJsTest {
    private val logger = testLogger()

    // Before the others in the list, and takes none of the entries.
    private val deaf = Recorder("deaf")
    private val sinks = listOf(Recorder("first"), Recorder("second"))
    private lateinit var installed: List<InstalledSink>

    @AfterTest
    fun cleanup() = logger.removeAll()

    /** Holds an entry whose first offer to the sink at [place] of [sinks] breaks off as the flush ends the hold. */
    private suspend fun flushTwiceBreakingOffAt(place: Int): FlushError? {
        val _ = logger.addOrFail(deaf, SinkConfig(LogLevel.WTF))
        installed = sinks.map { logger.addOrFail(it) }
        logger.holdUntilConfigured()
        logger.tag("app").i { "held" }
        refuseNextOffer(installed[place].runner)
        val refused = logger.flush().errorOrNull()
        val _ = logger.awaitFlushed()
        assertEquals(emptyList(), deaf.messages)
        return refused
    }

    private fun refuseNextOffer(runner: SinkRunner) {
        val refuse: (dynamic) -> Unit = js(
            """(function (runner) {
                for (var name in runner) if (name.indexOf('offer_') === 0) {
                    runner[name] = function () {
                        delete runner[name];
                        throw new RangeError('Maximum call stack size exceeded');
                    };
                    return;
                }
                throw new Error('no offer to refuse');
            })""",
        )
        refuse(runner)
    }

    private val written: List<List<String>>
        get() = sinks.map { sink -> sink.messages.filter { it == "held" } }

    private val health: List<SinkHealth>
        get() = installed.map { it.health.value }

    @Test
    fun `it stays held where the first sink that takes it did not get it`() = runTest {
        assertIs<FlushError.NoRoom>(flushTwiceBreakingOffAt(place = 0))

        assertEquals(listOf(listOf("held"), listOf("held")), written)
        assertEquals(List(2) { SinkHealth() }, health)
    }

    @Test
    fun `it is noted as lost where the next sink did not get it and does not reach the first again`() = runTest {
        val _ = flushTwiceBreakingOffAt(place = 1)

        assertEquals(listOf(listOf("held"), emptyList()), written)
        // The first has it, but is not told apart.
        assertEquals(List(2) { SinkHealth(hadNoRoom = true) }, health)
    }
}
