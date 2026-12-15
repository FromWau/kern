package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class FileOpensJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a folder opened for writing through kern's own open is NotRegularFile`() {
        val folder = dir / "folder"
        createDirectoriesRaw(folder)

        val failure = assertFailsWith<NotRegularFileFailure> { openFileSink(folder, append = false).close() }

        assertEquals(FileType.Directory, failure.type)
    }

    @Test
    fun `a file opened while its owner may read it is closed when its mode cannot be put back`() {
        val file = dir / "write-only"
        file.writeRaw("data")
        setFilePermissions(file, 0b010_000_000)
        var opened: FileChannel? = null
        var sets = 0
        val refusedRestore = { path: Path, bits: Int ->
            if (sets++ > 0) throw IOException("mode not put back")
            setFilePermissions(path, bits)
        }

        assertFailsWith<IOException> {
            withOwnerRead(file, refusedRestore) {
                FileChannel.open(file.toNio(), StandardOpenOption.READ).also { opened = it }
            }
        }

        assertFalse(assertNotNull(opened).isOpen)
    }
}
