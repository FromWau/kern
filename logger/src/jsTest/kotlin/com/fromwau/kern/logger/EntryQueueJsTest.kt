package com.fromwau.kern.logger

import kotlin.js.js
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * An [EntryQueue] whose offer breaks off at one call after the other, as on a full stack. Those on a [Long] alone,
 * which has methods on JS that can be replaced: a real stack ends at such a place too seldom for a test.
 */
class EntryQueueJsTest {
    private val methods = 1L.asDynamic().__proto__
    private val reset = mutableListOf<() -> Unit>()

    @AfterTest
    fun cleanup() = reset.forEach { it() }

    /** Has the [count]th call from now on to a method of a [Long] throw what the engine does, and then none. */
    private fun refuseCall(count: Int) {
        val refuse: (dynamic, Int) -> (() -> Unit) = js(
            """(function (methods, count) {
                var own = Object.getOwnPropertyNames(methods).filter(function (name) {
                    return name !== 'constructor' && typeof methods[name] === 'function';
                });
                var before = own.map(function (name) { return methods[name]; });
                var reset = function () {
                    own.forEach(function (name, at) { methods[name] = before[at]; });
                };
                var left = count;
                own.forEach(function (name, at) {
                    methods[name] = function () {
                        left -= 1;
                        if (left === 0) {
                            reset();
                            throw new RangeError('Maximum call stack size exceeded');
                        }
                        return before[at].apply(this, arguments);
                    };
                });
                return reset;
            })""",
        )
        reset += refuse(methods, count)
    }

    @Test
    fun `an entry whose offer breaks off at any call is not in the queue`() {
        val entry = LogEntry(Instant.fromEpochSeconds(1), "app", LogLevel.INFO, "entry")
        val refused = List(MOST_CALLS) { calls ->
            val queue = EntryQueue(capacity = 4, DropPolicy.Newest, onDropped = {})
            refuseCall(calls + 1)
            val isRefused = try {
                val _ = queue.offer(entry)
                false
            } catch (_: dynamic) {
                true
            }
            cleanup()
            val expected = if (isRefused) null else listOf(entry)
            assertEquals(expected, queue.take(limit = 4)?.entries, "call ${calls + 1} was refused: $isRefused")
            isRefused
        }

        assertTrue(refused.first(), "no call was refused")
        assertTrue(!refused.last(), "an offer makes more calls")
    }

    private companion object {
        const val MOST_CALLS = 200
    }
}
