package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class AppendingAndroidTest {
    private val dir = newTempDir()
    private val file = dir / "app.log"
    private val rotated = dir / "app.log.1"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a deleted file is Deleted through dev fd where there is no proc`() {
        val noProc = Paths.get(dir.toString(), "no-proc")
        val opened = openAppendFile(file, permissions = null, procFolder = noProc, onOpened = {}).assertSuccess()

        Files.delete(Paths.get(file.toString()))

        assertEquals(Ok(AppendState.Deleted), opened.state())
        opened.close()
    }

    @Test
    fun `a file rotated while it is being opened is not the one kept open`() {
        File(file.toString()).writeText("old\n")
        var rotate = true
        val opened = openAppendFile(file, permissions = null) {
            if (rotate) {
                rotate = false
                Files.move(Paths.get(file.toString()), Paths.get(rotated.toString()), StandardCopyOption.ATOMIC_MOVE)
                File(file.toString()).writeText("")
            }
        }.assertSuccess()

        assertEquals(Ok(Unit), opened.append("new\n".encodeToByteArray()))
        opened.close()

        assertEquals("new\n", File(file.toString()).readText())
        assertEquals("old\n", File(rotated.toString()).readText())
    }

    @Test
    fun `a log of another user rotated between its look and its open is opened again`() {
        file.writeRaw("old\n")
        var rotate = true
        val steps = OpenSteps(
            onHeld = {
                if (rotate) {
                    rotate = false
                    fileCalls.move(file, rotated)
                    file.writeRaw("")
                }
            },
            isMine = { false },
        )

        val opened = openAppendFile(file, permissions = null, steps = steps, onOpened = {}).assertSuccess()
        opened.append("new\n".encodeToByteArray()).assertSuccess()
        opened.close()

        assertEquals("new\n", file.readRaw())
        assertEquals("old\n", rotated.readRaw())
    }

    @Test
    fun `a file deleted while it is being opened leaks no handle`() {
        File(file.toString()).writeText("")
        var delete = true

        val opened = openAppendFile(file, permissions = null) {
            if (delete) {
                delete = false
                Files.delete(Paths.get(file.toString()))
            }
        }.assertSuccess()
        assertEquals(Ok(Unit), opened.append("after\n".encodeToByteArray()))
        opened.close()

        assertEquals(emptyList(), heldOpenAtOrBelow(file), "still open")
        assertEquals("after\n", File(file.toString()).readText())
    }

    @Test
    fun `the state and last byte of an open file look at no descriptor but its own`() {
        val looks = mutableListOf<String>()
        testBeforeDescriptorLook.set { link -> looks.add(Files.readSymbolicLink(link).toString()) }
        try {
            val log = file.openAppend(Reopen.WhenMoved()).assertSuccess()
            for (round in 0..2) {
                log.append("$round\n".encodeToByteArray()).assertSuccess()
                assertEquals(Ok('\n'.code.toByte()), log.lastByte())
                assertEquals(Ok(AppendState.Same), log.state())
                if (round == 0) moveOpenFile() else Files.delete(Paths.get(file.toString()))
                log.state().assertSuccess()
            }
            log.close()
        } finally {
            testBeforeDescriptorLook.set(null)
        }

        assertEquals(emptyList(), looks.filterNot { it.startsWith("$file") }.distinct())
    }

    @Test
    fun `a file replaced at every open is WriteFailed for Other saying so`() {
        File(file.toString()).writeText("")
        var replaced = 0
        val failure = openAppendFile(file, permissions = null) {
            Files.move(Paths.get(file.toString()), Paths.get("$file.${replaced++}"))
            File(file.toString()).writeText("")
        }.assertError<FileError.WriteFailed>()

        assertEquals(SystemCause.Other, failure.cause)
        assertEquals("replaced while it was being opened", failure.exception?.message)
    }

    @Test
    fun `an append file keeps no descriptor once it is closed twice or could not be opened`() {
        val opened = file.openAppend().assertSuccess()
        opened.close()
        // Has the numbers the closed file had, which a second close must leave alone.
        val others = List(4) { Files.newByteChannel(Paths.get(file.toString())) }
        opened.close()
        opened.finish().assertError<FileError.Closed>()
        others.forEach {
            it.size()
            it.close()
        }
        val finished = file.openAppend().assertSuccess()
        finished.finish().assertSuccess()
        finished.close()
        val _ = openAppendFile(file, permissions = null) { throw java.io.IOException("refused") }
            .assertError<FileError.WriteFailed>()

        assertEquals(emptyList(), heldOpenAtOrBelow(file), "still open")
    }

    private fun moveOpenFile() = fileCalls.move(file, rotated)
}
