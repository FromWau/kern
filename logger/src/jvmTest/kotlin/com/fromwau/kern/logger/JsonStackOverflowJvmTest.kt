package com.fromwau.kern.logger

import com.fromwau.kern.text.InternalKernApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A JSON line made where the stack is nearly full is one object, or none at all. */
@OptIn(InternalKernApi::class)
class JsonStackOverflowJvmTest {
    private val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.WARN, "one\ntwo", mapOf("a" to 1))
    private val lines = mutableSetOf<String>()

    private fun renderOnTheWayOut(render: (LogEntry, Timestamp) -> String): Int {
        val depth = try {
            renderOnTheWayOut(render)
        } catch (_: StackOverflowError) {
            0
        }
        if (depth < 2_000) {
            try {
                lines += render(entry, Timestamp.On)
            } catch (_: StackOverflowError) {
                // Not even the call fits.
            }
        }
        return depth + 1
    }

    @Test
    fun `every line made on a nearly full stack is a JSON object with the level`() {
        val render = lineRenderer(LogFormat.JSON)
        val whole = render(entry, Timestamp.On)

        val deep = Thread(null, { withRenderingReportsTo({}) { val _ = renderOnTheWayOut(render) } }, "deep", 256_000L)
        deep.start()
        deep.join()

        assertTrue(whole in lines, "$lines")
        assertTrue(lines.any { "could not be rendered" in it }, "$lines")
        lines.forEach { line ->
            val level = Json.parseToJsonElement(line).jsonObject.getValue("level")
            assertEquals("WARN", level.jsonPrimitive.content)
        }
    }
}
