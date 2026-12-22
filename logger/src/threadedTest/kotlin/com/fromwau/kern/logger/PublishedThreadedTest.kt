package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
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
}
