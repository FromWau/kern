package com.fromwau.kern.permissions

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AskedBeforeFileTest {
    private val dir: File = Files.createTempDirectory("asked").toFile()

    @AfterTest
    fun removeDir() {
        dir.deleteRecursively()
    }

    @Test
    fun `no file reads as never asked`() {
        assertFalse(AskedBeforeFile { File(dir, "asked") }.asked(Permission.Camera))
    }

    @Test
    fun `a recorded permission reads as asked in a later run`() {
        val file = File(dir, "asked")
        AskedBeforeFile { file }.record(Permission.Camera)

        val later = AskedBeforeFile { file }
        assertTrue(later.asked(Permission.Camera))
        assertFalse(later.asked(Permission.Notifications))
    }

    @Test
    fun `a permission recorded twice is kept once`() {
        val file = File(dir, "asked")
        val store = AskedBeforeFile { file }
        store.record(Permission.Camera)
        store.record(Permission.Camera)

        assertEquals(listOf("camera"), file.readLines())
    }

    @Test
    fun `a file that cannot be written reads as never asked`() {
        val store = AskedBeforeFile { File(File(dir, "missing"), "asked") }
        store.record(Permission.Camera)

        assertFalse(store.asked(Permission.Camera))
    }

    @Test
    fun `a file that cannot be read reads as never asked`() {
        val store = AskedBeforeFile { dir }

        assertFalse(store.asked(Permission.Camera))
    }
}
