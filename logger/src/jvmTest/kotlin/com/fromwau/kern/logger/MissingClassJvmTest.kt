package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.testClassPath
import java.io.File
import java.net.URLClassLoader
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Loses one entry and then writes one, before which its sink is due a warning. */
internal object LosingProgram {
    /** Puts what the sink took in [written], and returns how often it failed. */
    @JvmStatic
    fun run(written: MutableList<String>): Long {
        val sink = LogSink("loses one", onFailure = SinkFailure.Drop(backoff = Duration.ZERO)) { entry, _ ->
            check(entry.message != "lost")
            written += entry.message
            Ok(Unit)
        }
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink)), onReport = {}) }.assertSuccess()
        listOf("lost", "after").forEach { message ->
            logger.tag("app").i { message }
            val _ = logger.flush(5.seconds)
        }
        return logger.sinks.value.single().health.value.failures
    }
}

/** What a sink still gets where a class cannot load any more, as after its first use met a full heap. */
class MissingClassJvmTest {
    private val written = CopyOnWriteArrayList<String>()

    /** Runs [LosingProgram] in classes of its own, without the one called [missing]. */
    private fun runWithout(missing: String): Any? {
        val files = testClassPath.split(File.pathSeparator).map { File(it).toURI().toURL() }
        val loader = object : URLClassLoader(files.toTypedArray(), ClassLoader.getPlatformClassLoader()) {
            override fun findClass(name: String): Class<*> =
                if (name == missing) throw ClassNotFoundException(name) else super.findClass(name)
        }
        val program = loader.loadClass(LosingProgram::class.java.name)
        return program.getMethod("run", List::class.java).invoke(null, written)
    }

    @Test
    fun `a warning that cannot be made holds up no entry`() {
        val _ = runWithout(GapEntry::class.java.name)

        assertEquals(listOf("after"), written)
    }

    @Test
    fun `a warning needs no map builder`() {
        val _ = runWithout("kotlin.collections.builders.MapBuilder")

        assertEquals(2, written.size, "$written")
        assertTrue(written.first().startsWith("dropped 1 entry this sink did not take"), "$written")
    }

    // A worker that dies after the write has the next one note the failure once more.
    @Test
    fun `no worker dies for want of a random number`() =
        assertEquals(1L, runWithout("kotlin.random.Random"))
}
