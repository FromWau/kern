package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.Path
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

/** The program [NativeAccessDeniedJvmTest] starts on a JVM that denies native access: prints what a read answers. */
object NativeAccessDeniedProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val file = Path(args[0], "a.txt")
        println(file.readText())
        println(file.info())
        println(file.fileType())
        println(file.exists())
    }
}

class NativeAccessDeniedJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        val _ = dir.deleteRecursively()
    }

    @Test
    fun `a JVM that denies native access answers Unsupported for every file call and exists is false`() {
        // --illegal-native-access is there from Java 24 on.
        assumeTrue(Runtime.version().feature() >= 24, "no --illegal-native-access before JDK 24")
        val file = (dir / "a.txt").writeRaw("a")

        val denied = listOf("--illegal-native-access=deny")
        val run = runToEnd(javaCommand(NativeAccessDeniedProgram::class, dir.toString(), jvmArgs = denied))

        val unsupported = "Error(error=Unsupported(path=$file, why=NativeAccessDenied))"
        // The JVM announces _JAVA_OPTIONS from the environment on its own line.
        val printed = run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up ") }
        assertEquals(listOf(unsupported, unsupported, unsupported, "false"), printed, run.output)
    }
}
