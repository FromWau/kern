package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertTrue

class WorkingDirectoryMingwTest {
    @Test
    fun `the working directory is a full path with its drive`() {
        val folder = (workingDirectory() as Ok).value.toString()
        assertTrue(Regex("^[A-Za-z]:\\\\").containsMatchIn(folder) || folder.startsWith("\\\\"), folder)
    }
}
