package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.result.Result
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.Path

/** The program [UnencodableWatchJvmTest] starts under a C locale: prints every answer a watch of `größe.toml` gives. */
object UnencodableWatchProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val watcher = FileWatcher(Path(args[0], "größe.toml"))
        val answers = runBlocking { withTimeout(10.seconds) { watcher.metadata.toList() } }
        // By kind alone: an ASCII standard output would print the path with `?` for each letter it cannot spell.
        answers.forEach { answer ->
            val error = (answer as? Result.Error)?.error
            println((error as? FileError.InvalidName)?.let { "InvalidName ${it.reason}" } ?: answer.toString())
        }
    }
}

class UnencodableWatchJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        val _ = dir.deleteRecursively()
    }

    @Test
    fun `a watch of a name the JVM cannot spell under a C locale answers InvalidName and ends`() {
        val run = runToEnd(
            javaCommand(
                UnencodableWatchProgram::class,
                dir.toString(),
                jvmArgs = listOf("--enable-native-access=ALL-UNNAMED"),
            ),
            environment = mapOf("LANG" to "C", "LC_ALL" to "C"),
        )
        assertEquals(0, run.code, run.output)
        assertEquals(
            listOf("InvalidName Unencodable"),
            run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up") },
        )
    }
}
