package com.fromwau.kern.exec

import com.fromwau.kern.result.assertSuccess
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Runs [block] with the stdin of each child it starts written by [write] in place of the system. [write] returns null
 * when done, or the failure's message.
 */
expect fun <T> withStdinWrittenBy(
    write: (ByteArray) -> String?,
    block: () -> T,
): T

@OptIn(ExperimentalAtomicApi::class)
class StdinFailureTest {
    @Test
    fun `output that ends inside a character still arrives before a failed stdin write`() {
        val outputSeen = AtomicBoolean(false)
        val failing = { _: ByteArray ->
            val _ = eventually(5.seconds) { outputSeen.load() }
            "broken"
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
                    ChildEvent.Failed(ExecError.StdinFailed("broken")),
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
