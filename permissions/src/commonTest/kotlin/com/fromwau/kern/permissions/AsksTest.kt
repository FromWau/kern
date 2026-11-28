package com.fromwau.kern.permissions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class AsksTest {
    /** Asks whose every shown ask waits for [answer]. */
    private class Prompts(asksIn: CoroutineContext) {
        val asks = Asks<String, String>(asksIn)
        val shown = mutableListOf<String>()
        private val open = mutableListOf<CompletableDeferred<String>>()

        suspend fun ask(key: String): String = asks.ask(key) {
            val answer = CompletableDeferred<String>()
            open += answer
            shown += key
            answer.await()
        }

        fun answer(answer: String) {
            open.removeAt(0).complete(answer)
        }
    }

    private fun TestScope.prompts() = Prompts(asksIn())

    private fun TestScope.asksIn() = StandardTestDispatcher(testScheduler)

    private fun TestScope.request(prompts: Prompts, key: String) = async { prompts.ask(key) }

    @Test
    fun `a request waits for the open ask to close`() = runTest {
        val prompts = prompts()
        val first = request(prompts, "camera")
        val second = request(prompts, "network")
        runCurrent()

        assertEquals(listOf("camera"), prompts.shown)

        prompts.answer("allowed")
        runCurrent()

        assertEquals(listOf("camera", "network"), prompts.shown)
        assertTrue(first.isCompleted)
        assertFalse(second.isCompleted)
        prompts.answer("denied")
    }

    @Test
    fun `each ask answers its own requests`() = runTest {
        val prompts = prompts()
        val first = request(prompts, "camera")
        val second = request(prompts, "network")
        runCurrent()

        prompts.answer("allowed")
        runCurrent()
        prompts.answer("denied")

        assertEquals("allowed", first.await())
        assertEquals("denied", second.await())
    }

    @Test
    fun `asks are shown in the order the requests came`() = runTest {
        val prompts = prompts()
        val requests = listOf("a", "b", "c", "d").map { request(prompts, it) }
        runCurrent()

        repeat(requests.size) {
            prompts.answer("allowed")
            runCurrent()
        }

        assertEquals(listOf("a", "b", "c", "d"), prompts.shown)
    }

    @Test
    fun `a cancelled waiting request shows no ask`() = runTest {
        val prompts = prompts()
        val first = request(prompts, "camera")
        val second = request(prompts, "network")
        val third = request(prompts, "sensors")
        runCurrent()

        second.cancel()
        prompts.answer("allowed")
        runCurrent()

        assertEquals(listOf("camera", "sensors"), prompts.shown)
        assertEquals("allowed", first.await())
        prompts.answer("denied")
        assertEquals("denied", third.await())
    }

    @Test
    fun `a cancelled request with its ask open holds the next until the answer`() = runTest {
        val prompts = prompts()
        val first = request(prompts, "camera")
        val second = request(prompts, "network")
        runCurrent()

        first.cancel()
        runCurrent()

        assertEquals(listOf("camera"), prompts.shown)

        prompts.answer("allowed")
        runCurrent()
        prompts.answer("denied")

        assertEquals(listOf("camera", "network"), prompts.shown)
        assertEquals("denied", second.await())
    }

    @Test
    fun `requests for the key of the open ask share its answer`() = runTest {
        val prompts = prompts()
        val downloads = List(5) { request(prompts, "network") }
        runCurrent()

        prompts.answer("allowed")

        assertEquals(List(5) { "allowed" }, downloads.map { it.await() })
        assertEquals(listOf("network"), prompts.shown)
    }

    @Test
    fun `a request for the key of a waiting ask shares it and keeps its place`() = runTest {
        val prompts = prompts()
        val camera = request(prompts, "camera")
        val network = request(prompts, "network")
        val sensors = request(prompts, "sensors")
        val networkAgain = request(prompts, "network")
        runCurrent()

        prompts.answer("camera allowed")
        runCurrent()
        prompts.answer("network allowed")
        runCurrent()
        prompts.answer("sensors allowed")

        assertEquals(listOf("camera", "network", "sensors"), prompts.shown)
        assertEquals("camera allowed", camera.await())
        assertEquals("network allowed", network.await())
        assertEquals("network allowed", networkAgain.await())
        assertEquals("sensors allowed", sensors.await())
    }

    @Test
    fun `cancelling one sharer of a waiting ask leaves it for the others`() = runTest {
        val prompts = prompts()
        val camera = request(prompts, "camera")
        val first = request(prompts, "network")
        val second = request(prompts, "network")
        runCurrent()

        first.cancel()
        prompts.answer("camera allowed")
        runCurrent()
        prompts.answer("network allowed")

        assertEquals(listOf("camera", "network"), prompts.shown)
        assertEquals("camera allowed", camera.await())
        assertEquals("network allowed", second.await())
    }

    @Test
    fun `cancelling one sharer of an open ask leaves it for the others`() = runTest {
        val prompts = prompts()
        val first = request(prompts, "network")
        val second = request(prompts, "network")
        runCurrent()

        first.cancel()
        runCurrent()
        prompts.answer("allowed")

        assertEquals("allowed", second.await())
        assertEquals(listOf("network"), prompts.shown)
    }

    @Test
    fun `a request after its key was answered asks again`() = runTest {
        val prompts = prompts()
        val first = request(prompts, "network")
        runCurrent()
        prompts.answer("denied")
        assertEquals("denied", first.await())

        val second = request(prompts, "network")
        runCurrent()
        prompts.answer("allowed")

        assertEquals("allowed", second.await())
        assertEquals(listOf("network", "network"), prompts.shown)
    }

    @Test
    fun `an ask that answers while it is shown answers its request`() = runTest {
        val asks = Asks<String, String>(asksIn())

        assertEquals("allowed", asks.ask("camera") { "allowed" })
    }

    @Test
    fun `a throw from an ask is thrown from every request sharing it`() = runTest {
        val asks = Asks<String, String>(asksIn())
        val gate = CompletableDeferred<Unit>()
        val first = async { runCatching { asks.ask("camera") { gate.await(); throw IllegalStateException("prompt") } } }
        val second = async { runCatching { asks.ask("camera") { "never" } } }
        runCurrent()

        gate.complete(Unit)

        assertFailsWith<IllegalStateException> { first.await().getOrThrow() }
        assertFailsWith<IllegalStateException> { second.await().getOrThrow() }
    }

    @OptIn(DelicateCoroutinesApi::class)
    @Test
    fun `a sharer gets the answer after the dispatcher of the request that started the ask shut down`() = runTest {
        val asks = Asks<String, String>()
        val shown = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<String>()
        val firstThread = newSingleThreadContext("first request")
        val first = launch(firstThread) {
            val _ = asks.ask("camera") {
                shown.complete(Unit)
                answer.await()
            }
        }
        shown.await()
        val second = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { asks.ask("camera") { "never" } }

        first.cancelAndJoin()
        firstThread.close()
        answer.complete("allowed")

        assertEquals("allowed", withContext(Dispatchers.Default) { withTimeout(10.seconds) { second.await() } })
    }
}
