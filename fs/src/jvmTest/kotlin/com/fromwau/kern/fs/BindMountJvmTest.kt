package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Result
import com.fromwau.kern.test.support.io
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.files.SystemFileSystem
import org.junit.jupiter.api.Assumptions.assumeTrue

/** The program [BindMountJvmTest] starts in a namespace of its own: prints what each write onto `args[0]` answers. */
object BindMountWrites {
    @JvmStatic
    fun main(args: Array<String>) {
        val mounted = Path(args[0])
        for (mode in listOf(WriteMode.Atomic, WriteMode.Replace, WriteMode.Auto)) {
            when (val written = mounted.writeText(mode.toString().lowercase(), mode)) {
                is Result.Success -> println("$mode ${written.value.way}")
                is Result.Error -> println("$mode ${(written.error as? FileError.WriteFailed)?.cause ?: written.error}")
            }
        }
    }
}

class BindMountJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a write onto a bind-mounted file fails as Busy by rename and goes in place under Auto`() {
        assumeTrue(hostOs == HostOs.Linux, "only Linux has unshare and bind mounts")
        assumeTrue(runToEnd(listOf("unshare", "-rm", "true")).code == 0, "no user and mount namespaces here")
        val source = (dir / "source").writeRaw("old")
        val mounted = (dir / "mounted").writeRaw("covered")

        val script = "mount --bind \"\$1\" \"\$2\" && shift 2 && exec \"\$@\""
        val program = javaCommand(
            BindMountWrites::class,
            mounted.toString(),
            jvmArgs = listOf("--enable-native-access=ALL-UNNAMED"),
        )
        val namespace = listOf("unshare", "-rm", "sh", "-c", script, "sh", source.toString(), mounted.toString())
        val run = runToEnd(namespace + program)

        val printed = run.output.lines().filter { it.isNotBlank() && !it.startsWith("Picked up ") }
        assertEquals(listOf("Atomic Busy", "Replace Busy", "Auto InPlace"), printed, run.output)
        assertEquals("auto", source.readRaw())
        assertEquals(setOf("source", "mounted"), SystemFileSystem.list(dir.io).map { it.name }.toSet())
    }
}
