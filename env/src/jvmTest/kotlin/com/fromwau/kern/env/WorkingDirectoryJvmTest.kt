package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import java.lang.reflect.InvocationTargetException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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

    @Test
    fun `a getcwd that a native image has no entry for answers the folder the JVM started in`() {
        val missing = Getcwd { throw LinkageError("not registered") }
        assertEquals(Ok(Path(System.getProperty("user.dir"))), workingDirectoryWithoutProc(missing))
    }

    @Test
    fun `a JDK that cannot read its own folder as in a native image whose folder is gone is Refused`() {
        val refused = Err(WorkingDirectoryError.Refused(SystemCause.Other, errno = 0))
        assertEquals(refused, workingDirectoryWithoutProc(getcwd = null) { throw Error("Properties init") })
    }

    @Test
    fun `a full stack is no folder that cannot be read`() {
        assertFailsWith<StackOverflowError> {
            workingDirectoryWithoutProc(getcwd = null) { throw StackOverflowError() }
        }
    }
}
