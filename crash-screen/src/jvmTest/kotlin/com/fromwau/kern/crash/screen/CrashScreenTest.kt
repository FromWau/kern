@file:OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.asAwtTransferable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.dragAndDrop
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fromwau.kern.logger.timeRenderer
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class CrashScreenTest {
    @Test
    fun `it says which app stopped, on what and where`() = runComposeUiTest {
        setContent { CrashTheme { CrashScreen(REPORT) } }

        onNodeWithText("echo stopped because of a bug").assertIsDisplayed()
        onNodeWithText("java.lang.IllegalStateException: no track selected").assertIsDisplayed()
        onNodeWithText("at com.fromwau.echo.player.Queue.next(Queue.kt:42)").assertIsDisplayed()
    }

    @Test
    fun `it says when the app stopped below the frame and in the copied text`() = runComposeUiTest {
        var copied = ""
        setContent {
            CrashTheme {
                CrashScreen(
                    REPORT,
                    onCopy = { text ->
                        copied = text
                        true
                    },
                )
            }
        }

        val line = "on ${timeRenderer()(assertNotNull(REPORT.crashedAt))}"
        val time = onNodeWithText(line).assertIsDisplayed()
        val frame = onNodeWithText("at com.fromwau.echo.player.Queue.next(Queue.kt:42)")
        assertTrue(time.getUnclippedBoundsInRoot().top >= frame.getUnclippedBoundsInRoot().bottom)
        onNodeWithText("Copy report").performClick()
        waitForIdle()
        assertContains(copied, "(Queue.kt:42)\n$line\n")
    }

    @Test
    fun `a report without a time has no line for it`() = runComposeUiTest {
        setContent { CrashTheme { CrashScreen(REPORT.copy(crashedAt = null)) } }

        onNodeWithText("echo stopped because of a bug").assertIsDisplayed()
        onNodeWithText("on 2", substring = true).assertDoesNotExist()
        onNodeWithText("on null", substring = true).assertDoesNotExist()
    }

    @Test
    fun `Restart and Quit are missing without something to call`() = runComposeUiTest {
        setContent { CrashTheme { CrashScreen(REPORT) } }

        onNodeWithText("Restart").assertDoesNotExist()
        onNodeWithText("Quit").assertDoesNotExist()
        onNodeWithText("Copy report").assertIsDisplayed()
    }

    @Test
    fun `Restart and Quit call back`() = runComposeUiTest {
        val called = mutableListOf<String>()
        setContent {
            CrashTheme {
                CrashScreen(REPORT, onRestart = { called += "restart" }, onClose = { called += "close" })
            }
        }

        onNodeWithText("Restart").performClick()
        onNodeWithText("Quit").performClick()

        assertEquals(listOf("restart", "close"), called)
    }

    @Test
    fun `closeLabel is the label of the closing button`() = runComposeUiTest {
        var closed = 0
        setContent {
            CrashTheme { CrashScreen(REPORT, onClose = { closed++ }, closeLabel = "Continue") }
        }

        onNodeWithText("Quit").assertDoesNotExist()
        onNodeWithText("Continue").performClick()

        assertEquals(1, closed)
    }

    @Test
    fun `Copy hands over the whole report and says Copied`() = runComposeUiTest {
        var handedOver: String? = null
        setContent {
            CrashTheme {
                CrashScreen(
                    REPORT,
                    onCopy = { text ->
                        handedOver = text
                        true
                    },
                )
            }
        }

        onNodeWithText("Copy report").performClick()

        onNodeWithText("Copied").assertIsDisplayed()
        assertEquals(REPORT.text(), handedOver)
    }

    @Test
    fun `a copy that failed says Not copied`() = runComposeUiTest {
        setContent { CrashTheme { CrashScreen(REPORT, onCopy = { false }) } }

        onNodeWithText("Copy report").performClick()

        onNodeWithText("Not copied").assertIsDisplayed()
    }

    @Test
    fun `without onCopy the report goes to Compose's clipboard`() = runComposeUiTest {
        val clipboard = FakeClipboard()
        showWith(clipboard)

        onNodeWithText("Copy report").performClick()

        onNodeWithText("Copied").assertIsDisplayed()
        assertEquals(REPORT.text(), clipboard.text())
    }

    @Test
    fun `a clipboard another program holds says Not copied`() = runComposeUiTest {
        showWith(FakeClipboard(isBusy = true))

        onNodeWithText("Copy report").performClick()

        onNodeWithText("Not copied").assertIsDisplayed()
    }

    @Test
    fun `a system without a clipboard says Not copied`() = runComposeUiTest {
        showWith(FakeClipboard(system = "none"))

        onNodeWithText("Copy report").performClick()

        onNodeWithText("Not copied").assertIsDisplayed()
    }

    @Test
    fun `a clipboard that refuses without a word says Not copied`() = runComposeUiTest {
        showWith(FakeClipboard(system = RefusingClipboard()))

        onNodeWithText("Copy report").performClick()

        onNodeWithText("Not copied").assertIsDisplayed()
    }

    @Test
    fun `Quit stays where it is after a copy that worked`() = quitStaysAfterCopying(worked = true, label = "Copied")

    @Test
    fun `Quit stays where it is after a copy that failed`() =
        quitStaysAfterCopying(worked = false, label = "Not copied")

    @Test
    fun `a second copy with the same outcome shows that it happened`() = runComposeUiTest {
        var copies = 0
        setContent {
            CrashTheme {
                CrashScreen(
                    REPORT,
                    onCopy = {
                        copies++
                        false
                    },
                )
            }
        }
        onNodeWithText("Copy report").performClick()
        onNodeWithText("Not copied").assertIsDisplayed()

        // Stopped, or the clock could run past the moment between the two outcomes.
        mainClock.autoAdvance = false
        onNodeWithText("Not copied").performClick()
        mainClock.advanceTimeBy(100)
        onNodeWithText("Copy report").assertIsDisplayed()

        mainClock.advanceTimeBy(1_000)
        onNodeWithText("Not copied").assertIsDisplayed()
        assertEquals(2, copies)
    }

    @Test
    fun `the trace can be selected and copied by hand`() = runComposeUiTest {
        val clipboard = FakeClipboard()
        showWith(clipboard)

        val trace = onNodeWithText("Caused by", substring = true)
        trace.performMouseInput {
            dragAndDrop(start = percentOffset(0.01f, 0.01f), end = percentOffset(0.99f, 0.99f))
        }
        trace.performKeyInput { pressKey(Key.Copy) }
        waitForIdle()

        assertContains(assertNotNull(clipboard.text()), "Caused by: java.io.IOException: disk gone")
    }

    @Test
    fun `a report of 256 KiB is laid out in parts and scrolls to its end`() = runComposeUiTest {
        val frame = "\tat com.fromwau.echo.player.Queue.next(Queue.kt:42)\n"
        val trace = frame.repeat(256 * 1024 / frame.length) + "the last frame"
        setContent { CrashTheme { CrashScreen(REPORT.copy(trace = trace, recentLog = emptyList())) } }

        onNodeWithText("the last frame", substring = true).assertDoesNotExist()
        scrollTo("the last frame")

        onNodeWithText("the last frame", substring = true).assertIsDisplayed()
    }

    @Test
    fun `the keyboard scrolls the report while a button has the focus`() =
        // So low that a block of the trace is taller than what is seen of the report.
        runSkikoComposeUiTest(size = Size(600f, 400f)) {
            val trace = (1..400).joinToString("\n") { "at frame $it" }
            setContent {
                CrashTheme { CrashScreen(REPORT.copy(trace = trace, recentLog = emptyList()), onRestart = {}) }
            }
            val headline = onNodeWithText("echo stopped because of a bug")
            val firstBlock = onNodeWithText("at frame 1\n", substring = true)
            val top = firstBlock.getUnclippedBoundsInRoot().top
            val lastBlock = onNodeWithText("at frame 400", substring = true)
            val restart = onNodeWithText("Restart").requestFocus()
            fun press(key: Key) {
                restart.performKeyInput { pressKey(key) }
                waitForIdle()
            }

            press(Key.PageDown)
            // Not by the headline's node: the list keeps what it scrolled past composed until it is measured again.
            val page = top - firstBlock.getUnclippedBoundsInRoot().top
            assertTrue(page in 250.dp..350.dp, "$page")
            lastBlock.assertDoesNotExist()

            press(Key.PageUp)
            headline.assertIsDisplayed()
            assertEquals(top, firstBlock.getUnclippedBoundsInRoot().top)

            press(Key.MoveEnd)
            val end = lastBlock.getUnclippedBoundsInRoot()
            assertTrue(end.bottom <= 400.dp, "$end")

            press(Key.MoveHome)
            headline.assertIsDisplayed()
        }

    @Test
    fun `a saved report scrolls by keyboard before anything was clicked`() =
        runSkikoComposeUiTest(size = Size(600f, 400f)) {
            val trace = (1..400).joinToString("\n") { "at frame $it" }
            setContent { SavedReportContent(REPORT.copy(trace = trace), onContinue = {}) }
            val firstBlock = onNodeWithText("at frame 1\n", substring = true)
            val top = firstBlock.getUnclippedBoundsInRoot().top

            onRoot().performKeyInput { pressKey(Key.PageDown) }
            waitForIdle()

            assertTrue(firstBlock.getUnclippedBoundsInRoot().top < top)
        }

    @Test
    fun `it leaves the focus where the layout around it has it`() = runComposeUiTest {
        val requester = FocusRequester()
        setContent {
            // First, as the last one to ask gets the focus.
            LaunchedEffect(Unit) { val _ = requester.requestFocus() }
            CrashTheme {
                Column {
                    Box(Modifier.size(10.dp).testTag("the app's own").focusRequester(requester).focusable())
                    CrashScreen(REPORT)
                }
            }
        }

        onNodeWithTag("the app's own").assertIsFocused()
    }

    @Test
    fun `a message of 256 KiB in one line scrolls to its end`() = runComposeUiTest {
        val message = "x".repeat(256 * 1024) + " the last word"
        setContent { CrashTheme { CrashScreen(REPORT.copy(message = message)) } }

        scrollTo("the last word")

        onNodeWithText("the last word", substring = true).assertExists()
    }

    @Test
    fun `every button is whole on a narrow phone with a font twice as large`() =
        runSkikoComposeUiTest(size = Size(360f, 640f), density = Density(density = 1f, fontScale = 2f)) {
            setContent { CrashTheme { CrashScreen(REPORT, onRestart = {}, onClose = {}) } }

            listOf("Restart", "Copy report", "Quit").forEach { label ->
                val bounds = onNodeWithText(label).getUnclippedBoundsInRoot()
                assertTrue(bounds.left >= 0.dp && bounds.right <= 360.dp, "$label: $bounds")
                assertTrue(bounds.top >= 0.dp && bounds.bottom <= 640.dp, "$label: $bounds")
            }
            onNodeWithText("echo stopped because of a bug").assertIsDisplayed()
        }

    private fun quitStaysAfterCopying(
        worked: Boolean,
        label: String,
    ) = runComposeUiTest {
        setContent {
            CrashTheme { CrashScreen(REPORT, onRestart = {}, onClose = {}, onCopy = { worked }) }
        }
        val before = onNodeWithText("Quit").getUnclippedBoundsInRoot()

        onNodeWithText("Copy report").performClick()

        onNodeWithText(label).assertIsDisplayed()
        assertEquals(before, onNodeWithText("Quit").getUnclippedBoundsInRoot())
    }

    private fun ComposeUiTest.showWith(clipboard: Clipboard) {
        setContent {
            CompositionLocalProvider(LocalClipboard provides clipboard) {
                CrashTheme { CrashScreen(REPORT) }
            }
        }
    }

    private fun ComposeUiTest.scrollTo(text: String) {
        onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text, substring = true))
    }

    /** A clipboard of the test's own, as the system's belongs to whoever runs the tests. */
    private class FakeClipboard(
        private val isBusy: Boolean = false,
        private val system: Any = java.awt.datatransfer.Clipboard("test"),
    ) : Clipboard {
        private var entry: ClipEntry? = null

        @Deprecated("Compose reads the AWT clipboard through it.")
        override val nativeClipboard: Any get() = system

        override suspend fun getClipEntry(): ClipEntry? = entry

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            check(!isBusy) { "cannot open system clipboard" }
            entry = clipEntry
            (system as? java.awt.datatransfer.Clipboard)?.setContents(clipEntry?.asAwtTransferable, null)
        }

        fun text(): String? = entry?.asAwtTransferable?.getTransferData(DataFlavor.stringFlavor) as String?
    }

    /** Keeps nothing and does not say so, as AWT's on X11 where the X server refuses. */
    private class RefusingClipboard : java.awt.datatransfer.Clipboard("refusing") {
        override fun setContents(
            contents: Transferable?,
            owner: ClipboardOwner?,
        ) = Unit
    }
}

internal val REPORT = CrashReport(
    app = "echo",
    type = "java.lang.IllegalStateException",
    message = "no track selected",
    where = "com.fromwau.echo.player.Queue.next(Queue.kt:42)",
    // Without a fraction, which an Instant's own text leaves out and a log line does not, in any zone.
    crashedAt = Instant.parse("2027-01-01T22:10:04Z"),
    trace = """
        java.lang.IllegalStateException: no track selected
        	at com.fromwau.echo.player.Queue.next(Queue.kt:42)
        	at com.fromwau.echo.player.Player.skip(Player.kt:118)
        	at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:100)
        Caused by: java.io.IOException: disk gone
        	at com.fromwau.echo.library.Library.read(Library.kt:77)
        	... 3 more
    """.trimIndent(),
    recentLog = listOf(
        "2026-12-31T20:15:01.123+01:00 INFO    player - queue loaded",
        "2026-12-31T20:15:02.456+01:00 WARN    library - read failed",
    ),
)
