package com.fromwau.kern.fs

import com.fromwau.kern.dirs.AppDirs
import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class SuspendingBlocksTest {
    private val dir = newTempDir()
    private val app: AppDirs = BaseDirs(
        home = dir,
        configHome = dir / "config",
        dataHome = dir / "data",
        stateHome = dir / "state",
        cacheHome = dir / "cache",
        tempHome = dir / "tmp",
    ).forApp("app", Uuid.random()).assertSuccess()
    private val claim: Path = checkNotNull(app.temp.parentOrNull()) / ".${app.temp.nameOrEmpty()}.lock"
    private val lockFile = dir / "app.lock"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a writeStreamed block may suspend between its writes`() = runTest {
        val file = dir / "out.txt"

        val written = file.writeStreamed { out ->
            out.writeLine("first").assertSuccess()
            delay(1_000)
            out.writeLine("second").assertSuccess()
        }

        assertEquals(WriteWay.Renamed, written.assertSuccess().way)
        assertEquals("first\nsecond\n", file.readRaw())
    }

    @Test
    fun `a writeStreamed block cancelled midway places nothing and leaves no temp`() = runTest {
        val file = (dir / "out.txt").writeRaw("old")
        val started = CompletableDeferred<Unit>()
        val running = launch {
            val _ = file.writeStreamed { out ->
                out.writeLine("new").assertSuccess()
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()

        running.cancelAndJoin()

        assertEquals("old", file.readRaw())
        assertEquals(emptyList(), fileCalls.list(dir).filter { it.nameOrEmpty().endsWithText(".tmp") })
    }

    @Test
    fun `a suspending withRunTemp block ends with its folder and claim gone and its writer closed`() = runTest {
        if (!locksHere) return@runTest println(NO_LOCKS)
        var held: Writer? = null
        val outcome = app.withRunTemp { temp ->
            held = temp
            delay(1_000)
            temp.root.exists()
        }

        assertEquals(Ok(true), outcome)
        assertFalse(app.temp.exists())
        assertFalse(claim.exists())
        val temp = checkNotNull(held)
        assertEquals(Err(FileError.Closed(temp.root)), temp.list())
    }

    @Test
    fun `a withRunTemp block cancelled midway clears its folder and claim and closes its writer`() = runTest {
        if (!locksHere) return@runTest println(NO_LOCKS)
        val started = CompletableDeferred<Unit>()
        var held: Writer? = null
        val running = launch {
            val outcome = app.withRunTemp { temp ->
                held = temp
                started.complete(Unit)
                awaitCancellation()
            }
            // Once the block ran this does nothing; before, it fails the test at once rather than leave it waiting.
            started.completeExceptionally(AssertionError("withRunTemp never ran its block: $outcome"))
        }
        started.await()

        running.cancelAndJoin()

        assertFalse(app.temp.exists())
        assertFalse(claim.exists())
        claim.tryLock().assertSuccess().close()
        val temp = checkNotNull(held)
        assertEquals(Err(FileError.Closed(temp.root)), temp.list())
    }

    @Test
    fun `a withLock block may suspend and the lock is free once it returns`() = runTest {
        if (!locksHere) return@runTest println(NO_LOCKS)
        val outcome = lockFile.withLock {
            delay(1_000)
            "done"
        }

        assertEquals(Ok("done"), outcome)
        lockFile.tryLock().assertSuccess().close()
    }

    @Test
    fun `a withLock block cancelled midway lets go of the lock`() = runTest {
        if (!locksHere) return@runTest println(NO_LOCKS)
        val started = CompletableDeferred<Unit>()
        val running = launch {
            val outcome = lockFile.withLock {
                started.complete(Unit)
                awaitCancellation()
            }
            // Once the block ran this does nothing; before, it fails the test at once rather than leave it waiting.
            started.completeExceptionally(AssertionError("withLock never ran its block: $outcome"))
        }
        started.await()

        running.cancelAndJoin()

        lockFile.tryLock().assertSuccess().close()
    }
}
