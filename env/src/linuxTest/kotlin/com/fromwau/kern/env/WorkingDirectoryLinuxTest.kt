@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CValues
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.cValuesOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.chdir
import platform.posix.getcwd
import platform.posix.getpid
import platform.posix.mkdir
import platform.posix.rmdir
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkingDirectoryLinuxTest {
    @Test
    fun `the working directory is the folder the process is in`() {
        val folder = newFolder("in")
        inFolder(folder.encodeToByteArray()) { assertEquals(Ok(Path(folder)), workingDirectory()) }
        check(rmdir(folder) == 0)
    }

    @Test
    fun `a working directory that was deleted is Deleted`() {
        val folder = newFolder("deleted")
        inFolder(folder.encodeToByteArray()) {
            check(rmdir(folder) == 0)
            assertEquals(Err(WorkingDirectoryError.Deleted), workingDirectory())
        }
    }

    @Test
    fun `a working directory whose name is not UTF-8 comes back byte for byte`() {
        val folder = newFolder("raw")
        val inside = "$folder/a".encodeToByteArray() + 0xFF.toByte() + 'b'.code.toByte()
        check(mkdir(inside.cString(), "700".toUInt(8)) == 0)
        inFolder(inside) { assertEquals(Ok(Path(OsString.fromSystemBytes(inside))), workingDirectory()) }
        check(rmdir(inside.cString()) == 0)
        check(rmdir(folder) == 0)
    }

    private fun newFolder(name: String): String {
        val folder = "/tmp/kern-env-cwd-${getpid()}-$name"
        check(mkdir(folder, "700".toUInt(8)) == 0) { "cannot make $folder" }
        return folder
    }

    /** Runs [block] with the folder named by the bytes [folder] as the working directory, then goes back. */
    private fun inFolder(
        folder: ByteArray,
        block: () -> Unit,
    ) {
        val before = ByteArray(4096).usePinned { checkNotNull(getcwd(it.addressOf(0), 4096u)).toKString() }
        check(chdir(folder.cString()) == 0)
        try {
            block()
        } finally {
            check(chdir(before) == 0)
        }
    }

    private fun ByteArray.cString(): CValues<ByteVar> = cValuesOf(*this, 0)
}
