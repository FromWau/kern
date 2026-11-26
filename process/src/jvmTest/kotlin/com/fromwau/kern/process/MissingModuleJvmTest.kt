package com.fromwau.kern.process

import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.test.Test
import kotlin.test.assertEquals

/** The program [MissingModuleJvmTest] starts in a JVM without `jdk.unsupported`: prints what installing answers. */
object InstallWithoutSignals {
    @JvmStatic
    fun main(args: Array<String>) {
        println(onShutdownRequest { it.exitCode })
    }
}

class MissingModuleJvmTest {
    @Test
    fun `a JVM image without jdk unsupported answers MissingModule instead of throwing`() {
        val run = runToEnd(javaCommand(InstallWithoutSignals::class, jvmArgs = listOf("--limit-modules", "java.base")))

        assertEquals(0, run.code, run.output)
        assertEquals(
            "Error(error=MissingModule(module=jdk.unsupported))",
            run.output.lines().last { it.isNotBlank() },
            run.output,
        )
    }
}
