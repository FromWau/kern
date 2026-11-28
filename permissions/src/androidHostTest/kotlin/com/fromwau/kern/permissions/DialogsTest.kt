package com.fromwau.kern.permissions

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalCoroutinesApi::class)
class DialogsTest {
    @Test
    fun `a dialog answers what it is closed with`() = runTest {
        val dialogs = Dialogs<String>()
        val shown = mutableListOf<String>()
        val request = async { dialogs.show { shown += "camera" } }
        runCurrent()

        dialogs.close("allowed")

        assertEquals("allowed", request.await())
        assertEquals(listOf("camera"), shown)
    }

    @Test
    fun `an answer with no dialog open is dropped`() = runTest {
        val dialogs = Dialogs<String>()
        dialogs.close("stray")
        val request = async { dialogs.show { } }
        runCurrent()

        assertFalse(request.isCompleted)

        dialogs.close("allowed")

        assertEquals("allowed", request.await())
    }

    @Test
    fun `a dialog answered while it is being shown answers its request`() = runTest {
        val dialogs = Dialogs<String>()

        assertEquals("allowed", dialogs.show { dialogs.close("allowed") })
    }
}
