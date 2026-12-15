@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.test.support.io
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.io.files.SystemFileSystem
import platform.posix.getenv

/** Where [BindMountLinuxTest] mounted a file over another, set only in the namespace it runs its inner test in. */
private const val MOUNTED = "KERN_FS_TEST_MOUNTED"

class BindMountLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a write onto a bind-mounted file fails as Busy by rename and goes in place under Auto`() {
        if (inTestNamespace) return
        val log = dir / "namespace.log"
        if (!canUnshare(log)) return
        val source = (dir / "source").writeRaw("old")
        val mounted = (dir / "mounted").writeRaw("covered")

        val status = runTestAsNamespaceRoot(
            "com.fromwau.kern.fs.BindMountLinuxTest.writes onto the mounted file",
            log,
            "mount --bind \"\$1\" \"\$2\" && export $MOUNTED=\"\$2\"",
            source.toString(),
            mounted.toString(),
        )

        assertEquals(0, status, log.readRaw())
        assertEquals("auto", source.readRaw())
    }

    @Test
    fun `writes onto the mounted file`() {
        if (!inTestNamespace) return
        val mounted = Path(checkNotNull(getenv(MOUNTED)).toKString())

        val answers = listOf(WriteMode.Atomic, WriteMode.Replace, WriteMode.Auto).associateWith { mode ->
            when (val written = mounted.writeText(mode.toString().lowercase(), mode)) {
                is Result.Success -> Ok(written.value.way)
                is Result.Error -> (written.error as? FileError.WriteFailed)?.cause ?: written.error
            }
        }

        val expected = mapOf(
            WriteMode.Atomic to SystemCause.Busy,
            WriteMode.Replace to SystemCause.Busy,
            WriteMode.Auto to Ok(WriteWay.InPlace),
        )
        assertEquals(expected, answers)
        assertEquals("auto", mounted.readRaw())
        val folder = checkNotNull(mounted.parentOrNull()).io
        assertEquals(setOf("source", "mounted", "namespace.log"), SystemFileSystem.list(folder).map { it.name }.toSet())
    }
}
