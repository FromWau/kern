package com.fromwau.kern.crash.screen

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WhileShowingReportTest {
    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    /** Composes [content] once, lets [whileShown] look, and takes it down again. */
    private fun compose(
        whileShown: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        val recomposer = Recomposer(EmptyCoroutineContext)
        val composition = Composition(NoNodes(), recomposer)
        try {
            composition.setContent(content)
            whileShown()
            composition.dispose()
        } finally {
            recomposer.cancel()
        }
    }

    @AfterTest
    fun `no report is showing for the next test`() {
        while (Installed.isShowingReport) Installed.gateClosed()
    }

    @Test
    fun `the flag is set from the first composition until the report leaves`() {
        val seen = mutableListOf<Boolean>()
        compose(whileShown = { assertTrue(Installed.isShowingReport) }) {
            WhileShowingReport { seen += Installed.isShowingReport }
        }
        assertEquals(listOf(true), seen)
        assertFalse(Installed.isShowingReport)
    }

    @Test
    fun `the flag stays for the crash handler where the first composition throws`() {
        val _ = assertFailsWith<IllegalStateException> {
            compose(whileShown = {}) {
                WhileShowingReport { error("cannot draw it") }
            }
        }
        assertTrue(Installed.isShowingReport)
    }

    @Test
    fun `the flag stays while a newer gate still shows the report after an older one left`() {
        val older = Gate()
        val newer = Gate()
        older.dispose()
        assertTrue(Installed.isShowingReport)
        newer.dispose()
        assertFalse(Installed.isShowingReport)
    }

    @Test
    fun `a gate the user continued from counts once when it leaves as well`() {
        val continued = Gate()
        val other = Gate()
        continued.onDone()
        continued.onDone()
        assertTrue(Installed.isShowingReport)
        continued.dispose()
        assertTrue(Installed.isShowingReport)

        other.onDone()
        assertFalse(Installed.isShowingReport)
        other.dispose()
        assertFalse(Installed.isShowingReport)
    }

    /** A gate that shows a report until it is disposed of. */
    private class Gate {
        private val recomposer = Recomposer(EmptyCoroutineContext)
        private val composition = Composition(NoNodes(), recomposer)
        lateinit var onDone: () -> Unit
            private set

        init {
            composition.setContent { WhileShowingReport { done -> onDone = done } }
        }

        fun dispose() {
            composition.dispose()
            recomposer.cancel()
        }
    }
}
