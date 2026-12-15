package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toEscapedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class FailureRecordPrintTest {
    // A lone surrogate is no text, so toString() shows U+FFFD for it; the look-alike is that text itself.
    private val odd = Path("/srv/app" + Char(0xD800))
    private val lookAlike = Path(odd.toString())
    private val shown = odd.toEscapedString()
    private val relative = Path("app" + Char(0xD800))

    @Test
    fun `a WalkFailure prints its paths escaped`() = assertEquals(
        "WalkFailure(path=$shown, relative=${relative.toEscapedString()}, error=${FileError.NotFound(odd)})",
        WalkFailure(odd, relative, FileError.NotFound(odd)).toString(),
    )

    @Test
    fun `a ScanFailure prints its path escaped`() = assertEquals(
        "ScanFailure(path=$shown, error=${FileError.NotFound(odd)})",
        ScanFailure(odd, FileError.NotFound(odd)).toString(),
    )

    @Test
    fun `a StaleFailure prints its folder escaped`() = assertEquals(
        "StaleFailure(folder=$shown, error=${FileError.NotFound(odd)})",
        StaleFailure(odd, FileError.NotFound(odd)).toString(),
    )

    @Test
    fun `two paths that differ print apart in a failure record`() {
        assertEquals(lookAlike.toString(), odd.toString())
        failures(odd)
            .zip(failures(lookAlike))
            .forEach { (one, other) -> assertNotEquals(one, other) }
    }

    private fun failures(path: Path): List<String> = listOf(
        WalkFailure(path, Path("a"), FileError.NotFound(Path("a"))).toString(),
        ScanFailure(path, FileError.NotFound(Path("a"))).toString(),
        StaleFailure(path, FileError.NotFound(Path("a"))).toString(),
    )
}
