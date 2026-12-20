package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pre-opened on wasmtime only, as the build writes them: `/unlistable` holding `ok.txt` and `caf\xE9.txt`, and
 * `/unlistable-below` whose `sub` holds the same. An Apple host's APFS cannot hold `caf\xE9.txt`, so the build writes
 * `ok.txt` alone there.
 */
class WasiUnlistableTest {
    private val onlyUtf8NamesOnHost = testHostOs is HostOs.Apple
    private val folder = Path("/unlistable")
    private val unlistable = Err(FileError.UnlistableName(folder))

    @Test
    fun `a folder holding a name not in UTF-8 answers UnlistableName on wasmtime`() {
        if (wasiRuntime != WasiRuntime.Wasmtime) return println(WASMTIME_ONLY)
        if (onlyUtf8NamesOnHost) return println(NO_SUCH_NAME_ON_HOST)
        assertEquals(unlistable, folder.list())
        assertEquals(Ok("ok"), (folder / "ok.txt").readText())
    }

    @Test
    fun `a walk or delete reaching an unlistable folder names it`() {
        if (wasiRuntime != WasiRuntime.Wasmtime) return println(WASMTIME_ONLY)
        if (onlyUtf8NamesOnHost) return println(NO_SUCH_NAME_ON_HOST)
        assertEquals(unlistable, folder.walkTopDown())
        assertEquals(unlistable, folder.deleteRecursively())
        assertEquals(Ok("ok"), (folder / "ok.txt").readText())
    }

    @Test
    fun `a walk or delete reaching an unlistable folder below the root names that folder`() {
        if (wasiRuntime != WasiRuntime.Wasmtime) return println(WASMTIME_ONLY)
        if (onlyUtf8NamesOnHost) return println(NO_SUCH_NAME_ON_HOST)
        val sub = Path("/unlistable-below/sub")
        val failures = Path("/unlistable-below")
            .walkTopDown()
            .assertSuccess()
            .mapNotNull { it.errorOrNull() }
            .toList()
        assertEquals(listOf(WalkFailure(sub, Path("sub"), FileError.UnlistableName(sub))), failures)
        assertEquals(Err(FileError.UnlistableName(sub)), Path("/unlistable-below").deleteRecursively())
        assertEquals(Ok("ok"), (sub / "ok.txt").readText())
    }

    private companion object {
        const val WASMTIME_ONLY = "skipped: only wasmtime refuses to list a name not in UTF-8"
        const val NO_SUCH_NAME_ON_HOST = "skipped: the host's file system holds no name not in UTF-8, as APFS"
    }
}
