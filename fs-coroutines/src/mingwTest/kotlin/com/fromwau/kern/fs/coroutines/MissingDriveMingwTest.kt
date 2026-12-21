package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.test.support.io
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class MissingDriveMingwTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a file on a drive that is not there answers its lookup then WatchRefused as NotFound and asks again`() = runTest {
        val drive = ('D'..'Z').first { !SystemFileSystem.exists(Path("$it:/").io) }
        val file = Path("$drive:/config/app.toml")
        val asked = mutableListOf<Map<Path, Set<OsString>>>()

        val answers = file.changes(Watch.System(), StandardTestDispatcher(testScheduler)) { folders, _ ->
            asked += folders
            if (folders.keys.all { it.toString().startsWith("$drive:") }) FolderWatch.Missing else FakeWaker()
        }.produceIn(backgroundScope)
        runCurrent()
        // The first answer is what a lookup on a missing drive gives.
        val _ = answers.tryReceive().getOrNull()
        val refused = FileError.WatchRefused(file, SystemCause.NotFound, errno = null)
        assertEquals(Err(refused), answers.tryReceive().getOrNull())

        advanceTimeBy(1.seconds)
        runCurrent()

        assertEquals(List(2) { mapOf(Path("$drive:/config") to setOf(OsString("app.toml"))) }, asked)
    }

    /** A watch that never wakes. */
    private class FakeWaker : FolderWaker {
        override suspend fun next(dispatcher: CoroutineDispatcher): Wake = kotlinx.coroutines.awaitCancellation()

        override fun close() {}
    }
}
