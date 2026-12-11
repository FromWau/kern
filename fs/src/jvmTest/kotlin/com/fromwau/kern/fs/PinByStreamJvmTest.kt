package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinByStreamJvmTest {
    private val dir = newTempDir()
    private val folder = (dir / "folder").also { createDirectoriesRaw(it) }
    private val real = folder.realPath().assertSuccess()

    @AfterTest
    fun cleanUp() {
        folder.chmod(0b111_000_000).assertSuccess()
        dir.deleteTree()
    }

    @Test
    fun `a listing pin holds its folder until it is closed`() {
        val pin = pinByStream(real)
        heldOpenCount(real)?.let { assertTrue(it > 0) }

        pin.close()

        heldOpenCount(real)?.let { assertEquals(0, it) }
    }

    @Test
    fun `a listing pin keys the folder it holds as its path keys it`() {
        pinByStream(real).use { assertEquals(fileKeyOrNull(real), it.key) }
    }

    @Test
    fun `a listing pin of a folder it may not list holds nothing`() {
        folder.withMode(0b011_000_000, stillWorks = { folder.list() is Result.Success }) {
            val pin = pinByStream(real)
            heldOpenCount(real)?.let { assertEquals(0, it) }
            pin.close()
        }
    }

    @Test
    fun `a listing pin of nothing or a file is LevelMoved`() {
        assertFailsWith<LevelMoved> { pinByStream(dir / "missing") }
        assertFailsWith<LevelMoved> { pinByStream((dir / "file").writeRaw("x")) }
    }
}
