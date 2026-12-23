import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import sift.*
import sift.scan.*
import kotlin.random.Random
import kotlin.test.*

class SiftTest {
    private val sink = TestSink()
    private val logger = Logger()
    private val dir = "build/tmp/sift-${Random.nextLong()}"

    @BeforeTest
    fun setUp() {
        SystemFileSystem.createDirectories(Path(dir))
        listOf("a", "b").forEach { name ->
            SystemFileSystem.sink(Path("$dir/$name")).buffered().use { it.writeString("x\n") }
        }
    }

    @AfterTest
    fun tearDown() = logger.close().assertSuccess()

    private fun listen(level: LogLevel, tags: Map<String, LogLevel> = emptyMap()) = logger
        .configure { LoggerConfig(listOf(ConfiguredSink(sink, SinkConfig(level, tags = tags)))) }
        .assertSuccess()

    @Test
    fun `a missing path is logged once with its typed error`() = runTest {
        listen(LogLevel.INFO)
        Scanner(logger).scan("$dir/nope") { it.onError { error -> logProblem(logger.tag("sift"), error) } }
        val entry = sink.awaitEntry()
        assertEquals(LogLevel.WARN, entry.level)
        assertEquals("$dir/nope: no such file or folder", entry.message)
        assertEquals(ScanError.NoSuchPath("$dir/nope"), entry.error)
        logger.awaitFlushed().assertSuccess()
        assertEquals(1, sink.received.size)
    }

    @Test
    fun `log only shows one part`() = runTest {
        val options = parse(listOf("-q", "--log-only", "sift.walk=debug", dir))
        listen(options.level, options.only)
        Scanner(logger).scan(dir) { }
        logger.awaitFlushed().assertSuccess()
        assertEquals(listOf("sift.walk"), sink.received.map { it.tag }.distinct())
    }

    @Test
    fun `verbose logs every file with its size`() = runTest {
        listen(LogLevel.VERBOSE)
        Scanner(logger).scan(dir) { }
        logger.awaitFlushed().assertSuccess()
        val read = sink.received.filter { it.tag == "sift.read" }
        assertEquals(setOf("read $dir/a", "read $dir/b"), read.map { it.message }.toSet())
        assertEquals(listOf<Any?>(2, 2), read.map { it.fields["bytes"] })
    }

    @Test
    fun `a line for the person has no line break of its own`() = runTest {
        listen(LogLevel.INFO)
        logger.tag("sift").e { "bad\n\u001b[31mname" }
        assertEquals("sift: bad\\n\\033[31mname", personFormat(ansi = false).render(sink.awaitEntry()))
    }
}
