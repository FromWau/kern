package com.fromwau.kern.exec

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.assertSuccess
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Runs [block] with the stdin of each child it starts written by [write] in place of the system. [write] returns null
 * when done, or the failure.
 */
@OptIn(ExperimentalAtomicApi::class)
private fun <T> withStdinWrittenBy(
    write: (ByteArray) -> ExecError.StdinFailed?,
    block: () -> T,
): T {
    testStdinWrite.store(write)
    try {
        return block()
    } finally {
        testStdinWrite.store(null)
    }
}

@OptIn(ExperimentalAtomicApi::class)
class StdinFailureTest {
    @Test
    fun `output that ends inside a character still arrives before a failed stdin write`() {
        val outputSeen = AtomicBoolean(false)
        val failing = { _: ByteArray ->
            val _ = eventually(5.seconds) { outputSeen.load() }
            ExecError.StdinFailed(SystemCause.InputOutput, 5)
        }
        val command = sh("printf 'caf\\303'; exec sleep 5").copy(stdin = Stdin.Bytes(byteArrayOf(1)))
        val child = withStdinWrittenBy(failing) { SystemStarter.start(command).assertSuccess() }
        try {
            var text = ""
            while (text != "caf") {
                val event = child.next()
                assertTrue(event is ChildEvent.Output, "$event after \"$text\"")
                text += event.text
            }
            outputSeen.store(true)

            assertEquals(
                listOf(
                    ChildEvent.Output("�", ChildStream.Stdout),
                    ChildEvent.Failed(ExecError.StdinFailed(SystemCause.InputOutput, 5)),
                    null,
                ),
                listOf(child.next(), child.next(), child.next()),
            )
        } finally {
            child.stop(Signal.Kill).assertSuccess()
            child.detach()
        }
    }
}
