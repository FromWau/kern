package com.fromwau.kern.logger

import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** What one count of an entry that had no room means for each sink. */
class NoRoomCountsTest {
    private val debugForNet = SinkConfig(LogLevel.ERROR, tags = mapOf("net" to LogLevel.DEBUG))

    private fun NoRoomCounts.lost(sinks: Int): List<Int> = List(sinks) { lostTo(it) }

    /** Counts an entry at [level] that the sinks before [first] have. */
    private fun TagLevels.count(level: LogLevel, first: Int = 0) =
        countNoRoom(noRoom.cells, noRoomCell(level.severity, first))

    @Test
    fun `an entry counts once for each sink that takes it from the first without it on`() {
        listOf(2, 9, 17).forEach { size ->
            val levels = TagLevels(List(size) { SinkConfig(if (it == 1) LogLevel.ERROR else LogLevel.INFO) })

            levels.count(LogLevel.INFO)
            levels.count(LogLevel.WTF, first = size - 1)

            val expected = List(size) { (if (it == 1) 0 else 1) + (if (it == size - 1) 1 else 0) }
            assertEquals(expected, levels.noRoom.lost(size))
        }
    }

    @Test
    fun `an entry counts for each sink that takes the level for some tag`() {
        val levels = TagLevels(listOf(debugForNet, SinkConfig(LogLevel.INFO)))

        levels.count(LogLevel.DEBUG)
        levels.count(LogLevel.OFF)

        assertEquals(listOf(1, 0), levels.noRoom.lost(2))
    }

    @Test
    fun `an entry of the level OFF counts for no sink`() {
        val levels = TagLevels(listOf(SinkConfig(LogLevel.OFF), SinkConfig(LogLevel.VERBOSE)))

        levels.count(LogLevel.OFF)
        levels.count(LogLevel.WTF)

        assertEquals(listOf(0, 1), levels.noRoom.lost(2))
    }

    @Test
    fun `a sink keeps what was counted while other configs were in force`() = runTest {
        val logger = testLogger()
        val sink = Recorder("kept")
        val installed = logger.addOrFail(sink)
        fun countOne() = countNoRoom(logger.noRoomInForce[0], noRoomCell(LogLevel.INFO.severity))

        countOne()
        repeat(3) { round ->
            logger.configureHere { it.copy(sinks = listOf(ConfiguredSink(Recorder("$round"))) + it.sinks.last()) }
                .assertSuccess()
            countOne()
        }

        assertEquals(mapOf(DropCause.NO_ROOM to 4L), installed.health.value.droppedBy)
        logger.removeAll()
    }

    @Test
    fun `what counts for a sink once it was removed is in its health`() = runTest {
        val logger = testLogger()
        val installed = logger.addOrFail(Recorder("removed"))
        val cells = logger.noRoomInForce[0]

        logger.removeAll()
        countNoRoom(cells, noRoomCell(LogLevel.INFO.severity))

        assertEquals(mapOf(DropCause.NO_ROOM to 1L), installed.health.value.droppedBy)
    }
}
