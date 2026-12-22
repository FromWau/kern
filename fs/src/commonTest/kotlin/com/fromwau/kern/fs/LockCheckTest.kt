package com.fromwau.kern.fs

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class LockCheckTest {
    private val dir = newTempDir()
    private val lockFile = dir / ".app.lock"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a lock whose file is still at its path is held`() {
        if (!locksHere) return println(NO_LOCKS)
        lockFile.tryLock().assertSuccess().use {
            assertEquals(Ok(Unit), it.check())
        }
    }

    @Test
    fun `a lock whose file was deleted is LockLost`() {
        if (!locksHere) return println(NO_LOCKS)
        lockFile.tryLock().assertSuccess().use {
            fileCalls.delete(lockFile, mustExist = true)

            assertEquals(Err(FileError.LockLost(lockFile)), it.check())
        }
    }

    @Test
    fun `a lock whose file was deleted and made again at its path is LockLost`() {
        if (!locksHere) return println(NO_LOCKS)
        lockFile.tryLock().assertSuccess().use {
            fileCalls.delete(lockFile, mustExist = true)
            lockFile.writeRaw("")

            assertEquals(Err(FileError.LockLost(lockFile)), it.check())
        }
    }

    @Test
    fun `a lock whose file was moved away for another at its path is LockLost`() {
        if (!locksHere) return println(NO_LOCKS)
        lockFile.tryLock().assertSuccess().use {
            lockFile.moveTo(dir / "moved.lock").assertSuccess()
            lockFile.writeRaw("")

            assertEquals(Err(FileError.LockLost(lockFile)), it.check())
        }
    }

    @Test
    fun `a closed lock is Ok whatever is at its path`() {
        if (!locksHere) return println(NO_LOCKS)
        val lock = lockFile.tryLock().assertSuccess()
        lock.close()
        fileCalls.delete(lockFile, mustExist = true)

        assertEquals(Ok(Unit), lock.check())
    }

    @Test
    fun `a lock whose folder was removed is LockLost`() {
        if (!locksHere) return println(NO_LOCKS)
        val nested = dir / "state" / ".app.lock"

        nested.tryLock().assertSuccess().use {
            (dir / "state").deleteRecursively().assertSuccess()

            assertEquals(Err(FileError.LockLost(nested)), it.check())
        }
    }
}
