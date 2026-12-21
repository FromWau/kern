package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toEscapedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class SocketErrorTest {
    // A lone surrogate is no text, so toString() shows U+FFFD for it; the look-alike is that text itself.
    private val odd = Path("/run/app" + Char(0xD800))
    private val lookAlike = Path(odd.toString())
    private val shown = odd.toEscapedString()

    @Test
    fun `a SocketError prints its path escaped`() = assertEquals(
        listOf(
            "NotFound(path=$shown)",
            "InvalidPath(path=$shown, problem=Nul)",
            "Refused(path=$shown)",
            "Denied(path=$shown)",
            "PathTooLong(path=$shown)",
        ),
        socketErrors(odd).map { it.toString() },
    )

    @Test
    fun `a ListenError prints its path escaped`() = assertEquals(
        listOf(
            "InUse(path=$shown)",
            "AlreadyExists(path=$shown, type=Regular)",
            "NotFound(path=$shown)",
            "InvalidPath(path=$shown, problem=Nul)",
            "Denied(path=$shown)",
            "PathTooLong(path=$shown)",
        ),
        listenErrors(odd).map { it.toString() },
    )

    @Test
    fun `two paths that differ print apart in a socket error`() {
        assertEquals(lookAlike.toString(), odd.toString())
        socketErrors(odd)
            .zip(socketErrors(lookAlike))
            .forEach { (val first, val second) -> assertNotEquals(first.toString(), second.toString()) }
        listenErrors(odd)
            .zip(listenErrors(lookAlike))
            .forEach { (val first, val second) -> assertNotEquals(first.toString(), second.toString()) }
    }

    private fun socketErrors(path: Path): List<SocketError> = listOf(
        SocketError.NotFound(path),
        SocketError.InvalidPath(path, PathProblem.Nul),
        SocketError.Refused(path),
        SocketError.Denied(path),
        SocketError.PathTooLong(path),
    )

    private fun listenErrors(path: Path): List<ListenError> = listOf(
        ListenError.InUse(path),
        ListenError.AlreadyExists(path, FileType.Regular),
        ListenError.NotFound(path),
        ListenError.InvalidPath(path, PathProblem.Nul),
        ListenError.Denied(path),
        ListenError.PathTooLong(path),
    )
}
