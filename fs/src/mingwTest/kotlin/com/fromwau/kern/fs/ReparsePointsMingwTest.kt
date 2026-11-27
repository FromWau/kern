package com.fromwau.kern.fs

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import platform.windows.DWORDVar
import platform.windows.FSCTL_SET_REPARSE_POINT
import platform.windows.GENERIC_WRITE
import platform.windows.OPEN_EXISTING
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_DeviceIoControl as DeviceIoControl

@OptIn(ExperimentalForeignApi::class)
class ReparsePointsMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a junction to a folder reads as a link holding that folder`() {
        val target = dir / "target"
        createDirectoriesRaw(target)
        val junction = makeJunction(dir / "junction", target)

        assertEquals(Ok(FileType.Symlink), junction.fileType(followLinks = false))
        assertEquals(Ok(FileType.Directory), junction.fileType())
        assertEquals(Ok(true), junction.isSymlink())
        assertEquals(Ok(Path(inKotlinxSpelling(target.windowsName()))), junction.readSymlink())
    }

    @Test
    fun `deleting a junction removes the link and keeps its target folder`() {
        val target = dir / "target"
        createDirectoriesRaw(target)
        (target / "kept.txt").writeRaw("kept")
        val junction = makeJunction(dir / "junction", target)

        assertEquals(Ok(Unit), junction.delete())

        assertEquals(Err(FileError.NotFound(junction)), junction.fileType(followLinks = false))
        assertEquals(Ok(FileType.Regular), (target / "kept.txt").fileType())
    }

    // A deduplicated file keeps its data behind a reparse point that names nothing else, as a cloud placeholder does.
    // Without the filter that reads such data, following one fails, so only what is there itself is looked at.
    @Test
    fun `a reparse point that names no other entry reads as the file or folder it is`() {
        val file = (dir / "big.iso").writeRaw("data")
        val folder = dir / "folder"
        createDirectoriesRaw(folder)
        setReparsePoint(file, dedupData())
        setReparsePoint(folder, dedupData())

        assertEquals(Ok(FileType.Regular), file.fileType(followLinks = false))
        assertFalse(isSymlink(file))
        assertEquals(Ok(FileType.Directory), folder.fileType(followLinks = false))
        assertFalse(isSymlink(folder))
    }

    /** Makes [path] a junction to the folder [target], as `mklink /J` does, which needs no privilege. */
    private fun makeJunction(
        path: Path,
        target: Path,
    ): Path {
        createDirectoriesRaw(path)
        val print = target.windowsName().removePrefix(VERBATIM_PREFIX)
        setReparsePoint(path, junctionData(substitute = "\\??\\$print", print = print))
        return path
    }

    /** Gives [path], a file or folder, the reparse point [data], a REPARSE_DATA_BUFFER. */
    private fun setReparsePoint(
        path: Path,
        data: ByteArray,
    ) {
        val handle = openHandle(path, GENERIC_WRITE.convert(), OPEN_EXISTING, ENTRY_ITSELF.convert())
        assertTrue(handle != null, "opening $path for its reparse point failed with ${lastWindowsError()}")
        try {
            val done = memScoped {
                val returned = alloc<DWORDVar>()
                data.usePinned { pinned ->
                    DeviceIoControl(
                        handle,
                        FSCTL_SET_REPARSE_POINT.convert(),
                        pinned.addressOf(0),
                        data.size.convert(),
                        null,
                        0u,
                        returned.ptr,
                        null,
                    )
                }
            }
            assertTrue(done != 0, "making $path a reparse point failed with ${lastWindowsError()}")
        } finally {
            CloseHandle(handle)
        }
    }

    /** The REPARSE_DATA_BUFFER of a junction holding [substitute] and [print], each followed by a NUL. */
    private fun junctionData(
        substitute: String,
        print: String,
    ): ByteArray {
        val nul = Char(0)
        val names = "$substitute$nul$print$nul".flatMap { listOf(it.code.toByte(), (it.code shr 8).toByte()) }
        val bytes = mutableListOf<Byte>()
        fun short(value: Int) {
            bytes += value.toByte()
            bytes += (value shr 8).toByte()
        }
        short(MOUNT_POINT_TAG.toInt())
        short((MOUNT_POINT_TAG shr 16).toInt())
        short(MOUNT_POINT_FIELDS_BYTES + names.size)
        short(0)
        short(0)
        short(substitute.length * 2)
        short((substitute.length + 1) * 2)
        short(print.length * 2)
        return (bytes + names).toByteArray()
    }

    /** The REPARSE_DATA_BUFFER of a deduplicated file, its tag and four bytes of data. */
    private fun dedupData(): ByteArray {
        val tag = DEDUP_TAG.toInt()
        val header = listOf(tag, tag shr 8, tag shr 16, tag shr 24, 4, 0, 0, 0)
        return (header + listOf(1, 2, 3, 4)).map { it.toByte() }.toByteArray()
    }

    private companion object {
        const val DEDUP_TAG = 0x8000_0013u

        const val MOUNT_POINT_TAG = 0xA000_0003u
        const val MOUNT_POINT_FIELDS_BYTES = 8
    }
}
