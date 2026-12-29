package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.fileSize
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writer
import com.fromwau.kern.logger.CloseError
import com.fromwau.kern.logger.ConfigError
import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.DropPolicy
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.Logger
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.PlatformSink
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.logger.StderrSink
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.isError
import com.fromwau.kern.result.onError
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// The README's snippets, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    private val printed = mutableListOf<String>()

    /** Stands in for the `println` the README's examples call, so a test can read what they print. */
    private fun println(message: String) {
        printed += message
    }

    // Shadows the global Log, so the snippet closes a logger of this test's own.
    @Suppress("PropertyName")
    private val Log = Logger()

    @Test
    fun `the quick start writes one JSON line to app log`() {
        // The README's Path("app.log"), placed in this test's own folder.
        val file = FileSink(Path(dir, "app.log"), format = LogFormat.JSON)
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(file)) }
            .onError { error -> println("logging to the console only: $error") }

        Log.tag("App").i("version" to "1.2.0") { "started" }
        Log.close().onError { error -> println("log entries lost: $error") }

        assertEquals(emptyList<String>(), printed)
        val line = Path(dir, "app.log").lines().single()
        assertTrue("\"message\":\"started\"" in line, line)
        assertTrue("\"version\":\"1.2.0\"" in line, line)
    }

    @Test
    fun `the rolling example moves a full log to number 1`() {
        val state = dir.writer().assertSuccess()
        state.writeText("app.log", "x".repeat(9_999_999) + "\n").assertSuccess()

        val file = FileSink(state, "app.log", rolling = Rolling(maxBytes = 10_000_000, keep = 5))
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(file)) }
            .onError { error -> println("logging to the console only: $error") }
        Log.tag("App").i { "started" }
        Log.close().onError { error -> println("log entries lost: $error") }
        state.close()

        assertEquals(emptyList<String>(), printed)
        assertEquals(listOf("started"), Path(dir, "app.log").messages())
        assertEquals(Ok(10_000_000L), Path(dir, "app.log.1").fileSize())
    }

    @Test
    fun `the setup for those coming from Logback gives each package its level`() {
        val logs = dir.writer().assertSuccess()

        val file = FileSink(logs, "app.log", rolling = Rolling(maxBytes = 10_000_000, keep = 5))
        val levels = SinkConfig(
            level = LogLevel.INFO,
            tags = mapOf("com.example.db" to LogLevel.DEBUG, "org.apache.http" to LogLevel.WARN),
        )
        Log.configure { LoggerConfig(listOf(ConfiguredSink(PlatformSink(), levels), ConfiguredSink(file, levels))) }
            .onError { error -> println("keeping the console alone: $error") }
        listOf("com.example.db.Pool", "org.apache.http.wire", "App").forEach { tag ->
            Log.tag(tag).d { "$tag debug" }
            Log.tag(tag).i { "$tag info" }
        }
        Log.close().assertSuccess()
        logs.close()

        assertEquals(emptyList<String>(), printed)
        assertEquals(
            listOf("com.example.db.Pool debug", "com.example.db.Pool info", "App info"),
            Path(dir, "app.log").messages(),
        )
    }

    private class Exited(val status: Int) : Exception()

    /** Stands in for the one the recipe calls, so a test can read the status. */
    private fun exitProcess(status: Int): Nothing = throw Exited(status)

    /** The recipe of the logger's page on closing, with [file] as its log file. Returns the exit status. */
    private fun exitStatusOf(
        file: FileSink,
        run: () -> Int,
    ): Int {
        val console = StderrSink(drop = DropPolicy.Wait(1.seconds))

        fun closeLogs(): Boolean {
            val closed = Log.sinks.value.single { it.sink === file }.close(5.seconds)
            val failed = (Log.close(300.milliseconds).errorOrNull() as? CloseError.Failed)?.errors.orEmpty()
            if (closed.isError() && console.name !in failed) println("the log file is not complete: $closed")
            return !closed.isError()
        }

        fun main() {
            Log.configure { LoggerConfig(listOf(ConfiguredSink(console), ConfiguredSink(file))) }
                .onError { error ->
                    println("bad log settings: $error")
                    exitProcess(2)
                }
            val status = run()
            exitProcess(if (closeLogs()) status else maxOf(status, 1))
        }

        return assertFailsWith<Exited> { main() }.status
    }

    @Test
    fun `a command line tool closes its log file with every line in it`() {
        val arg = "${Path(dir, "tool.log")}"
        val file = FileSink(Path(arg), onFailure = SinkFailure.Drop(), drop = DropPolicy.Wait(10.seconds))

        val status = exitStatusOf(file) {
            repeat(3) { Log.tag("tool").i { "line $it" } }
            0
        }

        assertEquals(0, status)
        assertEquals(listOf("line 0", "line 1", "line 2"), Path(arg).messages())
        assertEquals(emptyList<String>(), printed)
    }

    @Test
    fun `a command line tool says that its log file could not be written`() {
        val file = FileSink(dir, onFailure = SinkFailure.Drop(), drop = DropPolicy.Wait(10.seconds))

        val status = exitStatusOf(file) {
            Log.tag("tool").i { "started" }
            0
        }

        assertEquals(1, status)
        assertTrue(printed.single().startsWith("the log file is not complete: "), "$printed")
    }

    @Test
    fun `a file that waits for room loses no line of a burst`() {
        val file = FileSink(Path(dir, "service.log"), drop = DropPolicy.Wait(10.seconds))
        Log.configure { LoggerConfig(listOf(ConfiguredSink(file))) }.assertSuccess()

        repeat(50_000) { Log.tag("service").i { "$it" } }
        Log.close().assertSuccess()

        assertEquals(List(50_000) { "$it" }, Path(dir, "service.log").messages())
    }

    @Test
    fun `a second sink on one path is refused and under another name has each entry in the file twice`() {
        val path = Path(dir, "app.log")
        Log.configure { LoggerConfig(listOf(ConfiguredSink(FileSink(path)))) }.assertSuccess()

        val refused = Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(FileSink(path))) }
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(FileSink(path, name = "second"))) }.assertSuccess()
        Log.tag("App").i { "started" }
        Log.close().assertSuccess()

        assertEquals(Err(ConfigError.NameTaken("file:$path")), refused)
        assertEquals(listOf("started", "started"), path.messages())
    }
}
