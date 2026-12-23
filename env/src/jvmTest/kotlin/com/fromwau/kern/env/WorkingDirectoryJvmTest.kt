package com.fromwau.kern.env

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import java.lang.reflect.InvocationTargetException
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkingDirectoryJvmTest {
    @Test
    fun `the working directory is the one the JVM started in`() {
        assertEquals(Ok(Path(System.getProperty("user.dir"))), workingDirectory())
    }

    @Test
    fun `a getcwd that fails by reflection answers the folder the JVM started in`() {
        val failing = Getcwd { throw InvocationTargetException(IllegalCallerException("no native access")) }
        assertEquals(Ok(Path(System.getProperty("user.dir"))), workingDirectoryWithoutProc(failing))
    }
}
