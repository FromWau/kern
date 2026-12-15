package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

/** The program [AppendSizeLimitJvmTest] starts under a file size limit: prints what one long append answers. */
object AppendPastSizeLimit {
    @JvmStatic
    fun main(args: Array<String>) {
        val file = Path(args[0])
        val appended: EmptyResult<FileError> = file.openAppend().assertSuccess().use { it.append(ByteArray(3000)) }
        when (appended) {
            is Result.Success -> println("Ok")
            is Result.Error -> when (val error = appended.error) {
                is FileError.PartlyWritten -> println("PartlyWritten ${error.written}")
                else -> println(error)
            }
        }
    }
}

class AppendSizeLimitJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `an append the file size limit cuts short is PartlyWritten with the bytes that went in`() {
        assumeTrue(runToEnd(listOf("bash", "-c", "ulimit -f 1")).code == 0, "no bash to set a file size limit")
        val file = dir / "app.log"

        // SIGXFSZ ignored, so the write past the limit fails with EFBIG rather than ending the JVM.
        val limited = listOf("bash", "-c", "trap '' XFSZ && ulimit -f 1 && exec \"\$@\"", "bash")
        val jvmArgs = listOf("-XX:-UsePerfData", "--enable-native-access=ALL-UNNAMED")
        val program = javaCommand(AppendPastSizeLimit::class, file.toString(), jvmArgs = jvmArgs)
        val run = runToEnd(limited + program)

        val printed = run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up ") }
        assertEquals(listOf("PartlyWritten 1024"), printed, run.output)
        assertEquals(1024L, file.info().assertSuccess().size)
    }
}
