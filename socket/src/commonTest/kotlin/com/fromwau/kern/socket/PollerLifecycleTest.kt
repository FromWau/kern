package com.fromwau.kern.socket

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** The one epoll and thread every socket of this process waits on, open only while a socket or server is. */
class PollerLifecycleTest {
    private val scratch = scratchDir()
    private val path = Path(scratch, "server")

    // A socket closed while its last write still drains is released once the drain ends, so an earlier test's
    // sockets may hold the poller a moment longer.
    @BeforeTest
    fun awaitQuiet() = runBlocking { eventually { pollerThreads() == 0 } }

    @AfterTest
    fun tearDown() {
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `many connections waiting at once are all answered by the one poller thread`() = runBlocking<Unit> {
        UnixSocketServer.listen(path).assertSuccess().use { server ->
            val serving = launch(Dispatchers.IO) {
                val _ = server.serve { client ->
                    repeat(ROUNDS) {
                        val line = client.readLine().assertSuccess()
                        client.write("$line back\n".encodeToByteArray()).assertSuccess()
                    }
                }
            }

            val answers = List(CONNECTIONS) { index ->
                async(Dispatchers.IO) {
                    UnixSocket.connect(path).assertSuccess().use { client ->
                        List(ROUNDS) { round ->
                            client.write("$index.$round\n".encodeToByteArray()).assertSuccess()
                            client.readLine()
                        }
                    }
                }
            }
            val heard = withTimeout(MANY_SETTLE) { answers.awaitAll() }

            assertEquals(List(CONNECTIONS) { index -> List(ROUNDS) { Ok("$index.$it back") } }, heard)
            assertEquals(1, pollerThreads())
            server.close()
            serving.join()
        }
    }

    @Test
    fun `the poller thread runs while a pair is open and is gone with its last end`() = runBlocking<Unit> {
        val before = socketDescriptors()
        (val left = one, val right = other) = UnixSocket.pair().assertSuccess()
        eventually { pollerThreads() == 1 }

        left.close()
        assertEquals(1, pollerThreads())
        right.close()

        assertEquals(0, pollerThreads())
        assertEquals(before, socketDescriptors())
    }

    @Test
    fun `a server alone keeps the poller and closing it leaves no descriptor or thread`() = runBlocking<Unit> {
        val before = socketDescriptors()
        val server = UnixSocketServer.listen(path).assertSuccess()
        eventually { pollerThreads() == 1 }

        server.close()

        assertEquals(0, pollerThreads())
        assertEquals(before, socketDescriptors())
    }

    @Test
    fun `a socket opened after the poller closed gets a poller of its own`() = runBlocking<Unit> {
        UnixSocket.pair().assertSuccess().let { (val one, val other) ->
            one.close()
            other.close()
        }

        (val left = one, val right = other) = UnixSocket.pair().assertSuccess()
        left.use {
            right.use {
                left.write("again\n".encodeToByteArray()).assertSuccess()
                assertEquals(Ok("again"), withTimeout(SETTLE) { right.readLine() })
            }
        }
        assertEquals(0, pollerThreads())
    }

    private companion object {
        const val CONNECTIONS = 200
        const val ROUNDS = 20
        val MANY_SETTLE = 30.seconds
        val SETTLE = 5.seconds
    }
}
