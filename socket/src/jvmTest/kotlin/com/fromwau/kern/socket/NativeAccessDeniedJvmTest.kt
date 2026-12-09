package com.fromwau.kern.socket

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The program [NativeAccessDeniedJvmTest] starts on a JVM that denies native access: prints what each call answers. */
object SocketsWithoutNativeAccess {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        println(UnixSocket.connect(Path(args[0], "file").toString()))
        println(UnixSocketServer.listen(Path(args[0], "server").toString()))
        println(UnixSocket.pair())
        println(OwnedFd(0).dup())
    }
}

class NativeAccessDeniedJvmTest {
    private val scratch = scratchDir()

    @AfterTest
    fun tearDown() {
        val _ = scratch.deleteRecursively()
    }

    @Test
    fun `a JVM that denies native access answers Unsupported for a connect a listen a pair and a dup`() {
        assumeTrue(Runtime.version().feature() >= 24, "no --illegal-native-access before JDK 24")
        // A file to connect to, since a connect finds a missing path NotFound before it reaches the system.
        Path(scratch, "file").writeText("").assertSuccess()
        val denied = listOf("--illegal-native-access=deny")

        val run = runToEnd(javaCommand(SocketsWithoutNativeAccess::class, scratch.toString(), jvmArgs = denied))

        // The JVM announces _JAVA_OPTIONS from the environment on its own line.
        val printed = run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up ") }
        assertEquals(
            listOf(
                "Error(error=Unsupported(why=NativeAccessDenied))",
                "Error(error=Unsupported(why=NativeAccessDenied))",
                "Error(error=Unsupported(why=NativeAccessDenied))",
                "Error(error=Unsupported(why=NativeAccessDenied))",
            ),
            printed,
            run.output,
        )
    }
}
