package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.errorOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/** A path no call can take is the one answer of textChanges, whichever way it watches. */
class TextChangesPathErrorTest {
    private val watches = listOf(Watch.System(), Watch.Poll(1.seconds), TextWatch.Read(1.seconds))

    // Virtual time: a flow that never ends times out here instead of hanging the test.
    private suspend fun Path.answers(watch: TextWatch) = withTimeout(60.seconds) {
        textChanges(maxBytes = 1024, watch = watch, dispatcher = Dispatchers.Unconfined).toList()
    }

    @Test
    fun `an empty path answers NotFound once and ends under every watch`() = runTest {
        for (watch in watches) {
            assertEquals(listOf(Err(FileError.NotFound(Path("")))), Path("").answers(watch), "$watch")
        }
    }

    @Test
    fun `a path holding a NUL answers InvalidName once and ends under every watch`() = runTest {
        for (watch in watches) {
            val answers = Path("app\u0000.toml").answers(watch)

            assertEquals(1, answers.size, "$watch: $answers")
            assertIs<FileError.InvalidName>(answers.single().errorOrNull(), "$watch")
        }
    }
}
