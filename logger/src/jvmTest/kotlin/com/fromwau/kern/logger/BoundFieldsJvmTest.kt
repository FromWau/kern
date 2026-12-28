package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.ZERO

class BoundFieldsJvmTest {
    private val reports = Reports()
    private val logger = testLogger(reports)

    @AfterTest
    fun cleanup() {
        val _ = Thread.interrupted()
        logger.removeAll()
    }

    @Test
    fun `an interrupt that ends a fields block stays set`() {
        val _ = logger.addOrFail(TestSink())
        val log = logger.tag("app").fields {
            Thread.sleep(10_000)
        }

        Thread.currentThread().interrupt()
        log.i { "entry" }

        assertTrue(Thread.interrupted(), "the thread's interrupt was cleared")
    }

    @Test
    fun `a fields block that throws ever new classes is reported 64 times`() {
        val _ = logger.addOrFail(TestSink())
        val log = logger.tag("app").fields { throw newThrowableClass() }

        repeat(70) { log.i { "entry" } }

        assertEquals(64, reports.size)
    }

    /** An instance of [ThrownFromNewLoader] from a class loader of its own, and so of a class of its own. */
    private fun newThrowableClass(): Throwable {
        val name = ThrownFromNewLoader::class.java.name
        val file = ThrownFromNewLoader::class.java.getResource("/${name.replace('.', '/')}.class")
        val bytes = checkNotNull(file).readBytes()
        val loader = object : ClassLoader(null) {
            override fun findClass(name: String): Class<*> = defineClass(name, bytes, 0, bytes.size)
        }
        return loader.loadClass(name).getDeclaredConstructor().newInstance() as Throwable
    }

    @Test
    fun `a fields block runs again on every thread after the stack overflowed around it`() {
        val expected = mapOf<String, Any?>("user" to "ada")
        repeat(200) { round ->
            val fields = BoundFields(listOf(FieldsBlock { putAll(expected) }))
            fun read(): Map<String, Any?> =
                fields.with(emptyMap(), FieldsWait(ZERO, onWait = null), onThrow = {}, onSkip = {})

            val sameThread = AtomicReference<Map<String, Any?>>()

            // Reads at every depth until the stack is full, which so ends at another place in each round.
            fun recurse(): Int {
                val _ = read()
                return recurse() + 1
            }
            val deep = Thread(
                null,
                {
                    try {
                        val _ = recurse()
                    } catch (_: StackOverflowError) {
                    }
                    sameThread.set(read())
                },
                "deep",
                200_000L + round * 97L,
            )
            deep.start()
            deep.join(5_000)
            assertEquals(expected, sameThread.get(), "on the thread that overflowed in round $round")

            val otherThread = AtomicReference<Map<String, Any?>>()
            thread { otherThread.set(read()) }.join(5_000)
            assertEquals(expected, otherThread.get(), "on another thread in round $round")
        }
    }

    @Test
    fun `a fields block runs again after the stack overflowed in code the JIT had just compiled`() {
        // Compiled while the program waits, so the overflow meets the same code each time. From JDK 22 on, that code
        // has no room left for any call the logger makes to mark the block as no longer running.
        val run = runToEnd(javaCommand(FieldsOverflowProgram::class, jvmArgs = listOf("-XX:-BackgroundCompilation")))

        assertContains(run.output, "same thread {user=ada}, another {user=ada}", message = "exit code ${run.code}")
    }
}

/** Reads a fields block at every depth until a large stack is full, then once more on that thread and on another. */
internal object FieldsOverflowProgram {
    private const val STACK = 4_000_000L

    private val expected = mapOf<String, Any?>("user" to "ada")

    private val fields = BoundFields(listOf(FieldsBlock { putAll(expected) }))

    private fun read(): Map<String, Any?> =
        fields.with(emptyMap(), FieldsWait(ZERO, onWait = null), onThrow = {}, onSkip = {})

    private fun recurse(): Int {
        val _ = read()
        return recurse() + 1
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val sameThread = AtomicReference<Map<String, Any?>>()
        val deep = Thread(
            null,
            {
                try {
                    val _ = recurse()
                } catch (_: StackOverflowError) {
                }
                sameThread.set(read())
            },
            "deep",
            STACK,
        )
        deep.start()
        deep.join(20_000)
        val otherThread = AtomicReference<Map<String, Any?>>()
        thread { otherThread.set(read()) }.join(20_000)
        println("same thread ${sameThread.get()}, another ${otherThread.get()}")
    }
}

/** Extends a class of the JDK, so a class loader without a parent finds all it needs. */
internal class ThrownFromNewLoader : java.lang.RuntimeException()
