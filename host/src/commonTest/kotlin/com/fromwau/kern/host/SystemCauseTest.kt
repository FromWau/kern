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
        val numbered = Errno.entries.mapNotNull { name -> name.valueHere()?.let { it to name } }
        val shared = numbered.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }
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
        assertEquals(SystemCause.Other, SystemCause.ofErrnoName("ENOTANAME"))
    }
}
