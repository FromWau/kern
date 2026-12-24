@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** A program whose first try to make [Log] fails, and whose next one is made by two threads at once. */
internal object MakingLogProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        MakingLog.before.store { throw OutOfMemoryError("for a test") }
        try {
            val _ = Log
            println("the first try did not fail")
        } catch (_: OutOfMemoryError) {
        }

        val bothThere = CyclicBarrier(2)
        MakingLog.before.store { val _ = bothThere.await(5, TimeUnit.SECONDS) }
        val made = arrayOfNulls<Logger>(2)
        List(2) { index -> thread { made[index] = Log } }.forEach { it.join() }
        println(if (made[0] != null && made[0] === made[1] && Log === made[0]) "one Log" else made.contentToString())
        exitProcess(0)
    }
}

/** A program whose first use of [Log] is on a stack so short that another thread makes it, and only that one can. */
internal object ShortStackLogProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val makers = CopyOnWriteArrayList<String>()
        MakingLog.before.store {
            makers += Thread.currentThread().name
            if (Thread.currentThread().name == "short") throw StackOverflowError("for a test")
        }
        var result = "Log was not used"
        val use = Runnable {
            result = runCatching { Log }.fold({ "one Log" }, { "threw $it at ${it.stackTrace.take(12)}" })
        }
        val short = Thread(null, use, "short", SHORT_STACK)
        short.start()
        short.join(20_000)
        println("$result, made on $makers")
        exitProcess(0)
    }
}

class MakingLogJvmTest {
    @Test
    fun `Log can be made after a try that failed, and two threads that make it get the same`() {
        val ended = runToEnd(javaCommand(MakingLogProgram::class), timeout = 20.seconds)

        assertEquals("one Log", ended.output.lines().last { it.isNotBlank() })
    }

    @Test
    fun `a thread short of stack gets the Log that another made for it`() {
        val ended = runToEnd(javaCommand(ShortStackLogProgram::class), timeout = 20.seconds)

        assertEquals("one Log, made on [kern-logger-loading]", ended.output.lines().last { it.isNotBlank() })
    }
}
