package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.NameProblem
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.list
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The program [FsTestJvmTest] starts with a java.io.tmpdir of its choosing: prints the platform temp root. */
object PrintPlatformTempRoot {
    @JvmStatic
    fun main(args: Array<String>) {
        println(platformTempRoot())
    }
}

class FsTestJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `setModifiedAt of a file of this user with mode 000 is WriteFailed`() {
        val file = dir / "locked.txt"
        file.writeText("a").assertSuccess()
        if (Files.getAttribute(Paths.get(file.toString()), "unix:uid") == 0) return
        file.chmod(0).assertSuccess()

        file.setModifiedAt(Instant.fromEpochSeconds(981_173_106)).assertError<FileError.WriteFailed>()
    }

    @Test
    fun `an interrupt while making a file is rethrown with the thread still interrupted`() {
        val interrupt = InterruptedException("stop")

        val thrown = assertFailsWith<InterruptedException> { made(dir / "fifo") { throw interrupt } }

        assertSame(interrupt, thrown)
        assertTrue(Thread.interrupted(), "the interrupt was cleared for whoever asked this thread to stop")
    }

    @Test
    fun `the platform temp root is java_io_tmpdir`() {
        assertEquals(Path(System.getProperty("java.io.tmpdir")), platformTempRoot())
    }

    @Test
    fun `a relative java_io_tmpdir gives the platform temp root slash tmp`() {
        val run = runToEnd(javaCommand(PrintPlatformTempRoot::class, jvmArgs = listOf("-Djava.io.tmpdir=relative")))

        // The JVM itself warns first that the folder does not exist.
        assertEquals(0, run.code, run.output)
        assertEquals("/tmp", run.output.lines().last { it.isNotBlank() }, run.output)
    }

    @Test
    fun `mkfifo of a name not in UTF-8 is InvalidName NotUtf8 and makes nothing`() {
        val fifo = dir / OsString.fromEncodedBytesOrNull(byteArrayOf(0x61, 0xFF.toByte(), 0x62))!!

        assertEquals(Err(FileError.InvalidName(fifo, NameProblem.NotUtf8)), fifo.mkfifo())
        assertEquals(Ok(emptyList()), dir.list())
    }
}
