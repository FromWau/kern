package com.fromwau.kern.ffm

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import kotlin.io.path.createTempDirectory
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SystemNumbersJvmTest {
    // Its mode is an argument of a variadic call, which Apple chips pass elsewhere than the named ones.
    private val openAt = FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT)

    @Test
    fun `this system makes a file once with its own flags and the working folder`() {
        if (hostOs == HostOs.Windows) return
        val open = libcHandle("openat", openAt, Linker.Option.firstVariadicArg(3), CapturedErrno.OPTION)
        val close = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
        val folder = createTempDirectory("kern-ffm")
        val flags = OpenFlag.WRONLY.bit or OpenFlag.CREAT.bit or OpenFlag.EXCL.bit or OpenFlag.CLOEXEC.bit
        try {
            Arena.ofConfined().use { arena ->
                val state = CapturedErrno.allocate(arena)
                val name = cString(arena, "${folder / "made"}")
                val made = open.invoke(state, AT_FDCWD, name, flags, OWNER_ONLY) as Int
                assertTrue(made >= 0, "errno ${CapturedErrno.of(state)}")
                assertEquals(0, close.invoke(made) as Int)
                assertTrue((folder / "made").exists())

                assertEquals(-1, open.invoke(state, AT_FDCWD, name, flags, OWNER_ONLY) as Int)
                assertEquals(EEXIST, CapturedErrno.of(state))
            }
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val OWNER_ONLY = 0x180
        const val EEXIST = 17
    }
}
