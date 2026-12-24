package com.fromwau.kern.logger

import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class CountWithoutRoomJvmTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() = logger.removeAll()

    @Test
    fun `log calls that fail without room on several threads at once are all counted`() {
        val installed = logger.addOrFail(Recorder())

        val threads = List(8) { thread { repeat(50_000) { installed.addWithoutRoom() } } }
        threads.forEach { it.join() }

        assertEquals(400_000, installed.health.value.dropped)
    }

    @Test
    fun `log calls that fail on the first full stacks of a program are all counted and none throws`() =
        assertEquals(setOf<String?>("0 threw, 0 missed"), outcomes(threads = 1).toSet())

    // Where not even the monitor has room, two threads at the same moment may count as one.
    @Test
    fun `log calls that fail on the first full stacks of several threads never throw`() =
        assertEquals(setOf<String?>("0 threw"), outcomes(threads = 8).map { it?.substringBefore(',') }.toSet())

    // In JVMs of their own, as a warm one has room there.
    private fun outcomes(threads: Int): List<String?> {
        val program = listOf(CountOnFullStacks::class.java.name, "$threads")
        return listOf(emptyList(), listOf("-Xint"), listOf("-XX:TieredStopAtLevel=1")).flatMap { mode ->
            outputsOf(List(3) { program }, heap = "256m", limit = 60.seconds, withStandardError = false, jvmArgs = mode)
        }.map { it?.trim() }
    }
}

/** Counts in the deepest frames of full stacks on as many threads as its argument says, and prints what went wrong. */
internal object CountOnFullStacks {
    /** What one thread did, in fields alone, as counting must find no call to make on a full stack. */
    private class Tally {
        @JvmField
        var frames = 0

        @JvmField
        var tries = 0

        @JvmField
        var thrown = 0
    }

    private fun recurse(installed: InstalledSink, tally: Tally): Int = try {
        recurse(installed, tally) + 1
    } catch (e: StackOverflowError) {
        if (tally.frames < 60) {
            tally.frames += 1
            tally.tries += 1
            try {
                installed.addWithoutRoom()
            } catch (_: Throwable) {
                tally.thrown += 1
            }
        }
        throw e
    }

    /** Has the stack end elsewhere for each [step]. */
    private fun startDeeper(step: Int, installed: InstalledSink, tally: Tally): Int =
        if (step == 0) recurse(installed, tally) else startDeeper(step - 1, installed, tally) + 1

    @JvmStatic
    fun main(args: Array<String>) {
        val installed = testLogger().addOrFail(Recorder())
        val tallies = List(args.single().toInt()) { Tally() }
        val threads = tallies.map { tally ->
            thread {
                repeat(50) { step ->
                    tally.frames = 0
                    try {
                        val _ = startDeeper(step, installed, tally)
                    } catch (_: StackOverflowError) {
                    }
                }
            }
        }
        threads.forEach { it.join() }

        val tries = tallies.sumOf { it.tries }
        val thrown = tallies.sumOf { it.thrown }
        val missed = tries - installed.health.value.dropped
        println(if (tries > 0) "$thrown threw, $missed missed" else "nothing overflowed")
    }
}
