package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A watch's duration that is not positive is the one answer of each flow that uses it. */
class NotPositiveWatchTest {
    private val dir = scratchDir()
    private val file = (dir / "app.toml").also { it.writeText("a = 1").assertSuccess() }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `changes under a Poll every that is not positive answers NotPositive once and ends`() = runTest {
        for (every in listOf(Duration.ZERO, (-1).seconds)) {
            assertEquals(listOf(Err(FileError.NotPositive(file, every))), file.changes(Watch.Poll(every)).toList())
        }
    }

    @Test
    fun `changes under a System backoff that is not positive answers NotPositive once and ends`() = runTest {
        for (wait in listOf(Duration.ZERO, (-1).seconds)) {
            val first = Watch.System(retryAfter = wait)
            val most = Watch.System(retryAtMost = wait)

            assertEquals(listOf(Err(FileError.NotPositive(file, wait))), file.changes(first).toList())
            assertEquals(listOf(Err(FileError.NotPositive(file, wait))), file.changes(most).toList())
        }
    }

    @Test
    fun `a FileWatcher with a Poll every that is not positive answers NotPositive once and ends`() = runTest {
        val answers = FileWatcher(file, Watch.Poll((-2).seconds)).changes.toList()

        assertEquals(listOf(Err(FileError.NotPositive(file, (-2).seconds))), answers)
    }

    @Test
    fun `textChanges under a Read every that is not positive answers NotPositive once and ends`() = runTest {
        for (every in listOf(Duration.ZERO, (-1).seconds)) {
            val answers = file.textChanges(maxBytes = 1024, watch = TextWatch.Read(every)).toList()

            assertEquals(listOf(Err(FileError.NotPositive(file, every))), answers)
        }
    }

    @Test
    fun `textChanges under a Watch whose duration is not positive answers NotPositive once and ends`() = runTest {
        val answers = file.textChanges(maxBytes = 1024, watch = Watch.Poll(Duration.ZERO)).toList()

        assertEquals(listOf(Err(FileError.NotPositive(file, Duration.ZERO))), answers)
    }
}
