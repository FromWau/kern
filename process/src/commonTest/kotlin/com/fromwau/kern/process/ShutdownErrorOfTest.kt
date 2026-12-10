package com.fromwau.kern.process

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import kotlin.test.Test
import kotlin.test.assertEquals

class ShutdownErrorOfTest {
    @Test
    fun `an install short of descriptors or threads or memory is OutOfResources`() {
        val short = listOf(Errno.EMFILE, Errno.ENFILE, Errno.EAGAIN, Errno.ENOMEM).mapNotNull { it.valueHere() }
        assertEquals(short.map { ShutdownError.OutOfResources }, short.map(::shutdownErrorOf))
    }

    @Test
    fun `any other install failure is System with its errno`() {
        val invalid = Errno.EINVAL.valueHere() ?: return
        assertEquals(ShutdownError.System(invalid), shutdownErrorOf(invalid))
    }
}
