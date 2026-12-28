package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Runs [call] once the stack is full, in each of the [innermost] calls on the way back, and then [after] with room. */
private fun onFullStack(innermost: Int, after: () -> Unit = {}, call: () -> Unit) {
    fun fill(): Int {
        val fromInnermost = try {
            fill() + 1
        } catch (_: StackOverflowError) {
            0
        }
        if (fromInnermost < innermost) call()
        return fromInnermost
    }
    val deep = Thread(null, {
        val _ = fill()
        after()
    }, "deep", 300_000L)
    deep.start()
    deep.join(20_000)
}

/** Logs from a full stack and prints whether every entry is written or counted, and told of by all that should. */
internal object NoRoomProgram {
    // Fields, as the calls that count them have no room for one.
    @JvmField
    var tries = 0

    @JvmField
    var thrown = 0

    @JvmField
    val logger = Logger().also { logger ->
        logger.configure {
            LoggerConfig(listOf("one", "two").map { ConfiguredSink(Recorder(it, capacity = 1_000_000)) })
        }.assertSuccess()
    }

    @JvmField
    val tagged = logger.tag("app")

    @JvmField
    val message: () -> String = { "deep" }

    @JvmStatic
    fun main(args: Array<String>) {
        repeat(3) { tagged.i { "loads the rest" } }
        val _ = logger.flush()
        repeat(20) {
            onFullStack(innermost = 200) {
                try {
                    tries++
                    tagged.i(message = message)
                } catch (_: StackOverflowError) {
                    // The call itself did not fit, so there was no log call.
                    thrown++
                }
            }
        }
        tagged.i { "after" }
        val lost = (logger.flush().errorOrNull() as? FlushError.Lost)?.lost
        val closed = (logger.close().errorOrNull() as? CloseError.Failed)?.errors

        val wrong = logger.sinks.value.mapNotNull { installed ->
            val sink = installed.sink as Recorder
            val written = sink.messages.count { it == "deep" }
            val noRoom = installed.health.value.droppedBy[DropCause.NO_ROOM] ?: 0
            val told = sink.entries.sumOf { it.warnsOf ?: 0 }
            val answered = listOf(lost?.get(installed.name)?.count, closed?.get(installed.name)?.single())
            when {
                noRoom == 0L -> "nothing had no room"
                written + noRoom != (tries - thrown).toLong() ->
                    "$tries tried, $thrown thrown, $written written, $noRoom"
                told != noRoom -> "told of $told instead of $noRoom"
                answered != listOf<Any?>(noRoom, SinkError.Lost(noRoom)) -> "answered $answered instead of $noRoom"
                "after" !in sink.messages -> "silent after it"
                else -> null
            }
        }
        println(if (wrong.isEmpty()) "fine" else "$wrong")
        exitProcess(0)
    }
}

/** Flushes and closes from a full stack and prints what else than a typed error or a result came of it. */
internal object NoRoomToWaitProgram {
    @JvmField
    var refused = 0

    @JvmField
    var thrown: Throwable? = null

    private var refusedWithRoom: Any? = null

    @JvmStatic
    fun main(args: Array<String>) {
        val sink = Recorder()
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val installed = logger.sinks.value.single()
        val calls = mapOf(
            "flush" to { logger.flush(Duration.ZERO) == Err(FlushError.NoRoom) },
            "close" to { logger.close(Duration.ZERO) == Err(CloseError.NoRoom) },
            "sink" to { installed.close(Duration.ZERO) == Err(CloseError.NoRoom) },
        )
        val call = calls.getValue(args.single())
        logger.tag("app").i { "loads the rest" }
        repeat(3) { val _ = call() }
        repeat(10) {
            val askAgain = {
                val flushed = logger.flush(5.seconds).errorOrNull()
                if (flushed is FlushError.CalledFromSink || flushed is FlushError.NoRoom) refusedWithRoom = flushed
            }
            onFullStack(innermost = 300, after = askAgain) {
                try {
                    if (call()) refused++
                } catch (e: StackOverflowError) {
                    // Its own frame did not fit where the logger is no part of the trace.
                    if (e.stackTrace.drop(1).any { it.methodName == "flush" || it.methodName == "close" }) thrown = e
                }
            }
        }
        logger.tag("app").i { "after" }
        val _ = logger.flush(5.seconds)
        val wrong = when {
            refused == 0 -> "never refused"
            thrown != null -> "threw at ${thrown!!.stackTrace.take(4)}"
            refusedWithRoom != null -> "refused with room: $refusedWithRoom"
            "after" !in sink.messages -> "silent after it"
            else -> null
        }
        println(wrong ?: "fine")
        exitProcess(0)
    }
}

/** What a full stack costs: the entry of a log call, counted, or the answer of a flush or close. */
class NoRoomJvmTest {
    private fun assertFine(vararg program: String) {
        val outputs =
            outputsOf(List(3) { program.toList() }, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(3) { "fine" }, outputs.map { it?.trimEnd()?.lines()?.last() ?: DID_NOT_END })
    }

    @Test
    fun `every entry logged on a full stack is written or counted and told of`() =
        assertFine(NoRoomProgram::class.java.name)

    @Test
    fun `a flush on a full stack returns a typed error`() = assertFine(NoRoomToWaitProgram::class.java.name, "flush")

    @Test
    fun `a close on a full stack returns a typed error`() = assertFine(NoRoomToWaitProgram::class.java.name, "close")

    @Test
    fun `a close of one sink on a full stack returns a typed error`() =
        assertFine(NoRoomToWaitProgram::class.java.name, "sink")
}
