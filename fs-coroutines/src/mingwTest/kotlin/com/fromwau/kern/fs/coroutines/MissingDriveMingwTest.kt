package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals

class MissingDriveMingwTest {
    @Test
    fun `a file on a drive that is not there answers its lookup then WatchRefused as NotFound and ends`() = runTest {
        val drive = ('D'..'Z').first { !SystemFileSystem.exists(Path("$it:/")) }
        val file = Path("$drive:/config/app.toml")
        val asked = mutableListOf<Map<Path, Set<String>>>()

        val answers = file.changes(Watch.System, StandardTestDispatcher(testScheduler)) { folders, _ ->
            asked += folders
            if (folders.keys.all { it.toString().startsWith("$drive:") }) FolderWatch.Missing else FakeWaker()
        }.toList()

        val refused = FileError.WatchRefused(file, SystemCause.NotFound, errno = null)
        // The first answer is what a lookup on a missing drive gives.
        assertEquals(2, answers.size)
        assertEquals(Err(refused), answers.last())
        assertEquals(listOf(mapOf(Path("$drive:/config") to setOf("app.toml"))), asked)
    }

    /** A watch that never wakes. */
    private class FakeWaker : FolderWaker {
        override suspend fun next(dispatcher: CoroutineDispatcher): Wake = kotlinx.coroutines.awaitCancellation()

        override fun close() {}
    }
}
