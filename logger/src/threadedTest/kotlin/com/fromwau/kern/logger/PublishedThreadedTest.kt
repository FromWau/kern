package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class PublishedThreadedTest {
    private val scope = CoroutineScope(Dispatchers.Default)

    @AfterTest
    fun cleanup() = scope.cancel()

    @Test
    fun `collectors see values in order and end at the newest`() = runTest {
        repeat(200) { round ->
            val published = Published(0, scope)
            val seen = List(3) { atomic(-1) }
            val outOfOrder = atomic(false)
            val collecting = seen.map { last ->
                scope.launch(Dispatchers.Unconfined) {
                    published.collect { value ->
                        if (value <= last.value) outOfOrder.value = true
                        last.value = value
                    }
                }
            }

            List(4) { scope.launch { repeat(50) { published.update { it + 1 } } } }.joinAll()

            assertEquals(200, published.value)
            eventually { seen.all { it.value == 200 } }
            assertTrue(!outOfOrder.value, "a collector saw an older value in round $round")
            collecting.forEach { it.cancel() }
        }
    }

    @Test
    fun `a collector that starts as the value changes does not miss the change`() = runTest {
        repeat(2_000) {
            val published = Published(0, scope)
            val collecting = scope.launch(start = CoroutineStart.DEFAULT) { val _ = published.first { it == 1 } }
            published.value = 1
            eventually { collecting.isCompleted }
        }
    }

    @Test
    fun `an equal value is not collected again`() = runTest {
        val published = Published("a", scope)
        val seen = atomic(emptyList<String>())
        val collecting = scope.launch(Dispatchers.Unconfined) { published.collect { seen.value += it } }

        published.value = "a"
        published.value = "b"
        eventually { seen.value.last() == "b" }

        assertEquals(listOf("a", "b"), seen.value)
        collecting.cancel()
    }

    @Test
    fun `a value is shown behind the one it depends on`() = runTest {
        repeat(50) {
            val first = Published(0, scope)
            val second = Published(0, scope, behind = first)
            val shownFirst = atomic(0)
            val missed = atomic(false)
            val seen = atomic(0)
            val collecting = listOf(
                scope.launch(Dispatchers.Unconfined) { first.collect { shownFirst.value = it } },
                scope.launch(Dispatchers.Unconfined) {
                    second.collect { value ->
                        if (shownFirst.value < value) missed.value = true
                        seen.value = value
                    }
                },
            )
            repeat(2_000) {
                first.update { it + 1 }
                second.update { it + 1 }
            }
            eventually { seen.value == 2_000 }
            collecting.forEach { it.cancel() }
            assertTrue(!missed.value, "a value was shown before the one it depends on")
        }
    }

    @Test
    fun `collectors see the next change after a round failed`() = runTest {
        val published = Published(0, scope)
        val seen = atomic(-1)
        val failed = atomic(false)
        val collecting = scope.launch(Dispatchers.Unconfined) { published.collect { seen.value = it } }
        eventually { seen.value == 0 }
        published.beforeShown = {
            failed.value = true
            error("full")
        }
        published.value = 1
        eventually { failed.value }
        published.beforeShown = null

        // The failing round may be under way still, and take the first of these with it.
        eventually {
            published.update { it + 1 }
            seen.value > 1
        }
        collecting.cancel()
    }

    @Test
    fun `collectors see a later change after a task ended before it began`() = runTest {
        val launches = atomic(0)
        val ended = Job().apply { cancel() }
        val losingFirst = object : CoroutineScope {
            override val coroutineContext: CoroutineContext
                get() = if (launches.getAndIncrement() == 0) ended else scope.coroutineContext
        }
        val published = Published(0, losingFirst)
        val seen = atomic(-1)
        val collecting = scope.launch(Dispatchers.Unconfined) { published.collect { seen.value = it } }
        eventually { seen.value == 0 }

        eventually {
            published.update { it + 1 }
            seen.value > 0
        }
        collecting.cancel()
    }

    @Test
    fun `a collector whose dispatcher throws stops no other one`() = runTest {
        val broken = atomic(false)
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (broken.value) error("shut down")
                Dispatchers.Default.dispatch(context, block)
            }
        }
        val first = Published(0, scope)
        val second = Published(0, scope, behind = first)
        val collected = List(4) { atomic(-1) }
        fun collect(published: Published<Int>, at: Int, on: CoroutineDispatcher): Job =
            scope.launch(on + CoroutineExceptionHandler { _, _ -> }) { published.collect { collected[at].value = it } }
        val collecting = listOf(
            collect(first, at = 0, on = Dispatchers.Default),
            collect(first, at = 1, on = dispatcher),
            collect(first, at = 2, on = Dispatchers.Default),
            collect(second, at = 3, on = Dispatchers.Default),
        )
        eventually { collected.all { it.value == 0 } }
        broken.value = true

        repeat(3) { round ->
            first.value = round + 1
            second.value = round + 1
            eventually { listOf(0, 2, 3).all { collected[it].value == round + 1 } }
        }
        collecting.forEach { it.cancel() }
    }

    @Test
    fun `a cancelled collector is not given the value that is there already`() = runTest {
        val published = Published(0, scope)
        val cancelled = Gate()
        val seen = atomic(emptyList<Int>())
        val collecting = scope.launch {
            published.collect {
                seen.value += it
                cancelled.await()
            }
        }
        eventually { seen.value == listOf(0) }
        // Listed after the first, so it is shown a value after that one.
        val later = atomic(0)
        val collectingLater = scope.launch(Dispatchers.Unconfined) { published.collect { later.value = it } }
        published.value = 1
        eventually { later.value == 1 }

        collecting.cancel()
        cancelled.open()
        collecting.join()

        assertEquals(listOf(0), seen.value)
        collectingLater.cancel()
    }
}
