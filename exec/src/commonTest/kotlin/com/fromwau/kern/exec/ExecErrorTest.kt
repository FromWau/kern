package com.fromwau.kern.exec

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toEscapedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ExecErrorTest {
    // A lone surrogate is no text, so toString() shows U+FFFD for it; the look-alike is that text itself.
    private val odd = Path("/srv/app" + Char(0xD800))
    private val lookAlike = Path(odd.toString())
    private val shown = odd.toEscapedString()

    @Test
    fun `an ExecError prints its path escaped`() = assertEquals(
        listOf(
            "WorkingDirectoryMissing(path=$shown)",
            "OutputFileFailed(path=$shown, stream=Stdout, cause=Denied, errno=13)",
            "HelperUnusable(why=NotStored, path=$shown, cause=Denied, errno=13)",
        ),
        errors(odd).map { it.toString() },
    )

    @Test
    fun `a HelperUnusable with no path prints null for it`() = assertEquals(
        "HelperUnusable(why=MissingFromJar, path=null, cause=null, errno=null)",
        ExecError.Unsupported.HelperUnusable(HelperProblem.MissingFromJar, path = null, cause = null, errno = null)
            .toString(),
    )

    @Test
    fun `two paths that differ print apart in an ExecError`() {
        assertEquals(lookAlike.toString(), odd.toString())
        errors(odd)
            .zip(errors(lookAlike))
            .forEach { (val first, val second) -> assertNotEquals(first.toString(), second.toString()) }
    }

    @Test
    fun `an argv word past 64 characters prints whole`() {
        val word = "a".repeat(100)
        val argv = listOf(OsString("echo"), OsString(word))

        assertEquals(
            "StartFailed(argv=[echo, $word], cause=Denied, errno=13)",
            ExecError.StartFailed(argv, SystemCause.Denied, errno = 13).toString(),
        )
    }

    private fun errors(path: Path): List<ExecError> = listOf(
        ExecError.WorkingDirectoryMissing(path),
        ExecError.OutputFileFailed(path, ChildStream.Stdout, SystemCause.Denied, errno = 13),
        ExecError.Unsupported.HelperUnusable(HelperProblem.NotStored, path, SystemCause.Denied, errno = 13),
    )
}
