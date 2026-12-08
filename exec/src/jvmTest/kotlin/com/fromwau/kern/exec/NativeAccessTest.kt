package com.fromwau.kern.exec

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.assertError
import com.fromwau.kern.test.support.javaCommand
import kotlin.test.Test
import kotlin.test.assertEquals

class NativeAccessTest {
    @Test
    fun `a JDK that denies native access starts nothing and answers NativeAccessDenied`() {
        // --illegal-native-access is there from Java 24 on.
        if (Runtime.version().feature() < 24) return
        val events = Command(javaCommand(StartEcho::class, jvmArgs = listOf("--illegal-native-access=deny"))).events()

        val expected = "${ExecError.Unsupported.Platform(NativeUnavailable.NativeAccessDenied)}\n"
        assertEquals(expected, events.text(ChildStream.Stdout), events.text(ChildStream.Stderr))
    }
}

/** Starts `echo hi` in a JVM of its own and prints the error its start answers. */
object StartEcho {
    @JvmStatic
    fun main(args: Array<String>) {
        println(SystemStarter.start(Command(listOf("/bin/echo", "hi"))).assertError())
    }
}
