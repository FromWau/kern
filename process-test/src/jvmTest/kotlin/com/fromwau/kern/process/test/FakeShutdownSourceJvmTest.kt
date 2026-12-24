package com.fromwau.kern.process.test

import com.fromwau.kern.process.ShutdownError
import com.fromwau.kern.process.ShutdownRequest
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

private const val ROUNDS = 20_000

class FakeShutdownSourceJvmTest {
    /** What [first] and [second] return when two threads run them at once, for each of [ROUNDS] fakes. */
    private fun <T> racing(
        newSource: () -> FakeShutdownSource = ::FakeShutdownSource,
        first: (FakeShutdownSource) -> T,
        second: (FakeShutdownSource) -> T,
        check: (FakeShutdownSource, List<T>) -> Unit,
    ) {
        val threads = Executors.newFixedThreadPool(2)
        try {
            repeat(ROUNDS) {
                val source = newSource()
                val ready = AtomicInteger()
                val calls = listOf(first, second).map { call ->
                    threads.submit(
                        Callable {
                            // No barrier, which wakes one thread too long before the other for them to meet.
                            ready.incrementAndGet()
                            while (ready.get() < 2) Thread.onSpinWait()
                            call(source)
                        },
                    )
                }
                check(source, calls.map { it.get() })
            }
        } finally {
            threads.shutdownNow()
        }
    }

    @Test
    fun `only one of two installs at the same time succeeds`() {
        racing<EmptyResult<ShutdownError>>(
            first = { it.onShutdownRequest {} },
            second = { it.onShutdownRequest {} },
        ) { _, installs ->
            assertEquals(setOf(Ok(Unit), Err(ShutdownError.AlreadyInstalled)), installs.toSet())
        }
    }

    @Test
    fun `a second request at the same time as the first decides the exit code`() {
        racing(
            newSource = { FakeShutdownSource().also { assertEquals(Ok(Unit), it.onShutdownRequest(exitCode = 7) {}) } },
            first = { it.request(ShutdownRequest.Terminate) },
            second = { it.request(ShutdownRequest.Terminate) },
        ) { source, _ ->
            assertEquals(ShutdownRequest.Terminate.exitCode, source.exitCode)
        }
    }
}
