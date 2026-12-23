package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.permissions
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writer
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.isSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.io.File
import kotlin.system.exitProcess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

private const val MADE = "the sink is made"
private const val DONE = "the sink is closed"

/**
 * A program that makes a [FileSink] at a path or through a writer, as its first argument says, on the folder of its
 * second. With a third argument it first writes on a heap with only so many bytes free, and lets go of the heap. It
 * then writes, rolls, reopens, fails to open and closes, and says which of those did not work.
 */
internal object FileSinkProgram {
    private const val LARGEST = 65_536
    private const val MAX_BYTES = 1_000L

    private val time = TestTimeSource()

    private fun make(
        kind: String,
        folder: String,
    ): FileSink {
        val rolling = Rolling(MAX_BYTES, keep = 1)
        val sink = if (kind == "path") {
            FileSink(Path("$folder/app.log"), rolling = rolling)
        } else {
            FileSink(Path(folder).writer().assertSuccess(), "app.log", rolling = rolling)
        }
        return sink.also { it.timeSource = time }
    }

    private fun FileSink.writes(message: String): Boolean =
        write(entry.copy(message = message), SinkConfig()).isSuccess()

    private fun writeOnFullHeap(
        sink: FileSink,
        bytesFree: Int,
    ) {
        val held = arrayOfNulls<ByteArray>(400_000)
        var size = 0
        // The last few bytes too: a loop over the sizes would need an iterator, which a full heap has no room for.
        var bytes = LARGEST
        while (bytes >= 16) {
            try {
                while (size < held.size) {
                    held[size] = ByteArray(bytes)
                    size++
                }
            } catch (_: OutOfMemoryError) {
            }
            bytes /= 16
        }
        repeat(bytesFree / LARGEST) { held[it] = null }
        try {
            val _ = sink.writes("full")
        } catch (_: Throwable) {
        }
        while (size > 0) held[--size] = null
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val folder = File(args[1])
        val log = File(folder, "app.log")
        val rolled = File(folder, "app.log.1")
        val away = File("$folder-away")
        // Uses once what only this program needs, so that none of it is loaded after the mark.
        check(!log.delete() && !rolled.exists() && !away.renameTo(away))
        time += 0.seconds
        check(entry.message == "hello")
        var worked = ""

        val sink = make(args[0], args[1])
        println(MADE)
        if (args.size > 2) writeOnFullHeap(sink, args[2].toInt())

        time += 2.seconds
        if (sink.writes("one")) worked += "write "
        if (sink.writes("x".repeat(MAX_BYTES.toInt())) && rolled.exists()) worked += "roll "
        time += 1.seconds
        if (log.delete() && sink.writes("two") && log.exists()) worked += "reopen "
        time += 1.seconds
        val isAway = folder.renameTo(away) && folder.createNewFile()
        if (isAway && !sink.writes("three") && folder.delete() && away.renameTo(folder)) worked += "fail "
        if (sink.writes("four")) worked += "recover "
        if (sink.close().isSuccess()) worked += "close"
        println(DONE)
        println("worked: " + worked)
        exitProcess(0)
    }
}

class FileSinkLoadingJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanup() {
        dir.deleteRecursively().assertSuccess()
    }

    private fun outputOf(
        kind: String,
        vararg options: String,
        jvmArgs: List<String>,
    ): String {
        val folder = File("$dir", (listOf(kind) + options).joinToString("-"))
        check(folder.mkdir())
        val command = javaCommand(FileSinkProgram::class, kind, "$folder", *options, jvmArgs = jvmArgs)
        return runToEnd(command).output
    }

    @Test
    fun `a sink once made loads nothing a full heap could break to write roll reopen fail or close`() {
        // A class with an initializer, or one made for an invokedynamic call: a full heap can break both for good.
        val breakable = Regex("""Initializing '([^']+)' \(0x|^(\S*\$\$\S*) source:""", RegexOption.MULTILINE)
        val logged = listOf("-Xlog:class+init=info:stdout:none", "-Xlog:class+load=info:stdout:none")
        for (kind in listOf("path", "writer")) {
            val output = outputOf(kind, jvmArgs = logged)

            assertContains(output, "worked: $EVERYTHING")
            // Sure to be loaded late, or this found nothing because the JVM words it another way.
            assertContains(output.substringAfter(DONE), Regex("""Initializing 'java/lang/Shutdown' \(0x"""))
            val late = breakable
                .findAll(output.substringAfter(MADE).substringBefore(DONE))
                .map { it.groupValues[1] + it.groupValues[2] }
            // The JDK makes these of a method handle it called often enough, and does without where that fails.
            assertEquals(emptyList(), late.filterNot { it.startsWith("java/lang/invoke/LambdaForm") }.toList(), kind)
        }
    }

    @Test
    fun `a full heap at the first write leaves the sink able to write roll and reopen`() {
        // Around what a first write needs that loads everything, so that it would fail in one class or another.
        val sizes = listOf(256, 512, 768, 1024)
        for (kind in listOf("path", "writer")) {
            val ends = sizes.associateWith { outputOf(kind, "${it * 1024}", jvmArgs = listOf("-Xmx64m")) }
            assertEquals(
                sizes.associateWith { "worked: $EVERYTHING" },
                ends.mapValues { it.value.lines().lastOrNull { line -> line.startsWith("worked") } ?: it.value },
                kind,
            )
        }
    }

    @Test
    fun `where proc is an ordinary folder loading changes nothing in it`() {
        val folder = File("$dir")
        for (content in listOf("java\n", "")) {
            val comm = File(folder, "comm").apply { writeText(content) }
            Path("$comm").chmod(0b110_100_100).assertSuccess()

            rehearse("$dir")

            assertEquals(listOf("comm"), folder.list().orEmpty().toList())
            assertEquals(content, comm.readText())
            assertEquals("rw-r--r--", Path("$comm").permissions().assertSuccess().toString())
        }
    }

    private companion object {
        const val EVERYTHING = "write roll reopen fail recover close"
    }
}
