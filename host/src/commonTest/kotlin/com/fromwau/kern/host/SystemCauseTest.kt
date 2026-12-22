package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals

class SystemCauseTest {
    @Test
    fun `each errno this platform numbers maps to its own cause`() {
        Errno.entries.forEach { name ->
            val value = name.valueHere() ?: return@forEach
            assertEquals(name.cause, SystemCause.ofErrno(value), "$name = $value")
        }
    }

    @Test
    fun `no two errno names this platform numbers share a value`() {
        val shared = Errno.entries
            .groupBy { it.valueHere() }
            .filterKeys { it != null }
            .filterValues { it.size > 1 }
        assertEquals(emptyMap(), shared)
    }

    @Test
    fun `an errno kern does not name is Other`() {
        assertEquals(SystemCause.Other, SystemCause.ofErrno(-1))
    }

    @Test
    fun `an errno name such as Node gives maps to its cause and an unknown one to Other`() {
        assertEquals(SystemCause.NoSpace, SystemCause.ofErrnoName("ENOSPC"))
        assertEquals(SystemCause.Denied, SystemCause.ofErrnoName("EPERM"))
        assertEquals(SystemCause.IsADirectory, SystemCause.ofErrnoName("EISDIR"))
        assertEquals(SystemCause.Unsupported, SystemCause.ofErrnoName("ENOSYS"))
        assertEquals(SystemCause.Unsupported, SystemCause.ofErrnoName("ENOTSUP"))
        assertEquals(SystemCause.Other, SystemCause.ofErrnoName("ENOTANAME"))
    }

    @Test
    fun `EAGAIN from a call that starts a process or thread is a limit reached and not a call that would wait`() {
        val again = Errno.EAGAIN.valueHere() ?: return
        assertEquals(SystemCause.NoResources, SystemCause.ofStartErrno(again))
        assertEquals(SystemCause.WouldBlock, SystemCause.ofErrno(again))
        assertEquals(SystemCause.Denied, SystemCause.ofStartErrno(Errno.EACCES.valueHere() ?: return))
    }

    @Test
    fun `each Win32 error kern types stands for its cause`() {
        val expected = mapOf(
            5u to SystemCause.Denied,
            65u to SystemCause.Denied,
            1314u to SystemCause.Denied,
            2u to SystemCause.NotFound,
            3u to SystemCause.NotFound,
            15u to SystemCause.NotFound,
            53u to SystemCause.NotFound,
            67u to SystemCause.NotFound,
            19u to SystemCause.ReadOnly,
            39u to SystemCause.NoSpace,
            112u to SystemCause.NoSpace,
            1295u to SystemCause.NoSpace,
            1921u to SystemCause.Loop,
            4392u to SystemCause.LinkAboveRoot,
            80u to SystemCause.AlreadyExists,
            183u to SystemCause.AlreadyExists,
            4u to SystemCause.TooManyOpenFiles,
            8u to SystemCause.NoResources,
            14u to SystemCause.NoResources,
            87u to SystemCause.InvalidInput,
            131u to SystemCause.InvalidInput,
            120u to SystemCause.Unsupported,
            170u to SystemCause.Busy,
            223u to SystemCause.FileTooLarge,
            267u to SystemCause.NotFound,
            336u to SystemCause.IsADirectory,
            1117u to SystemCause.InputOutput,
            206u to SystemCause.NameTooLong,
        )
        assertEquals(expected, expected.mapValues { (val code = key) -> SystemCause.ofWindowsError(code) })
    }

    @Test
    fun `a Win32 error with no cause of its own is Other`() {
        val untyped = listOf(0u, 21u, 32u, 33u, 123u, 145u, 161u)
        assertEquals(untyped.map { SystemCause.Other }, untyped.map { SystemCause.ofWindowsError(it) })
    }
}
