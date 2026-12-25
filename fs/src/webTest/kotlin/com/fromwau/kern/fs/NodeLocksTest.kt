@file:OptIn(ExperimentalWasmJsInterop::class, InternalKernApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.TimeSource

// Another process takes the lock here, so the answers are those of the OS and not of this process's own gate.
class NodeLocksTest {
    private val dir = Path(nodeMakeTempFolder())
    private val lockFile = Path(dir, "app.lock")
    private val ready = Path(dir, "ready")
    private var holder: ChildProcess? = null

    @AfterTest
    fun cleanUp() {
        val _ = holder?.kill("SIGKILL")
        pythonLocks.free()
        nodeRemoveTree(dir.toString())
    }

    @Test
    fun `a lock held by another Node process is LockBusy until that process is killed`() {
        lockFile.tryLock().assertSuccess().close()
        val started = spawnNodeHolder(nodeHolder(), lockFile.toString(), ready.toString())
        holder = started
        waitForReady()

        val named = started.pid.toLong().takeIf { hostOs == HostOs.Linux }
        assertEquals(Err(FileError.LockBusy(lockFile, named, waited = Duration.ZERO)), lockFile.tryLock())

        assertTrue(started.kill("SIGKILL"))
        lockFile.tryLockAfterHolderEnds().close()
    }

    @Test
    fun `a lock held by a Python process is LockBusy and on Linux names it`() {
        if (pythonLocks.isMissing) return println(NO_PYTHON)
        lockFile.tryLock().assertSuccess().close()
        assertEquals("taken", pythonLocks.take(lockFile.toString()))

        val named = pythonLocks.pid.toLong().takeIf { hostOs == HostOs.Linux }
        assertEquals(Err(FileError.LockBusy(lockFile, named, waited = Duration.ZERO)), lockFile.tryLock())
    }

    @Test
    fun `a lock held here keeps a Python lock out until it is released`() {
        if (pythonLocks.isMissing) return println(NO_PYTHON)
        val lock = lockFile.tryLock().assertSuccess()

        assertEquals("busy", pythonLocks.take(lockFile.toString()))

        lock.close()
        assertEquals("taken", pythonLocks.take(lockFile.toString()))
    }

    @Test
    fun `a lock one descriptor holds keeps out another descriptor of this process`() {
        if (hostOs != HostOs.Linux) return println(NO_OFD_LOCKS)
        // Each worker thread has its own in-process gate, so two workers meet only at the OS lock, as these two do.
        val first = tryOsLock(lockFile)
        try {
            assertIs<OsLock.Held>(first)
            assertEquals(OsLock.Busy(holderPid = null), tryOsLock(lockFile))
        } finally {
            (first as? OsLock.Held)?.release?.invoke()
        }
    }

    @Test
    fun `closing another descriptor on the lock file keeps the lock held`() {
        if (hostOs != HostOs.Linux) return println(NO_OFD_LOCKS)
        val lock = lockFile.tryLock().assertSuccess()

        nodeFs.closeSync(nodeFs.openSync(lockFile.toNodeBuffer(), nodeFs.constants.O_RDONLY, 0))

        assertEquals("busy", lockInAnotherProcess(lockFile.toString()))
        lock.close()
        assertEquals("taken", lockInAnotherProcess(lockFile.toString()))
    }

    @Test
    fun `isProcessRunning is true for a system process this user may not signal`() {
        // kill answers EPERM: for init run as anyone but root, for Windows' System, which even an admin may not end.
        assertTrue(isProcessRunning(if (hostOs == HostOs.Windows) WINDOWS_SYSTEM_PID else INIT_PID))
    }

    @Test
    fun `sleepMillis waits at least as long as asked and printToStandardError returns`() {
        val start = TimeSource.Monotonic.markNow()

        assertTrue(sleepMillis(SLEEP_MILLIS))
        printToStandardError("kern.fs: NodeLocksTest wrote this line")

        assertTrue(start.elapsedNow().inWholeMilliseconds >= SLEEP_MILLIS - 1)
    }

    private fun waitForReady() {
        repeat(WAIT_TRIES) {
            if (fileKeyOrNull(ready) != null) return
            val _ = sleepMillis(WAIT_STEP_MILLIS)
        }
        error("the holder never took the lock")
    }

    private fun Path.tryLockAfterHolderEnds(): FileLock {
        repeat(WAIT_TRIES) {
            val taken = tryLock()
            if (taken is Result.Success) return taken.value
            val _ = sleepMillis(WAIT_STEP_MILLIS)
        }
        error("the lock was never freed when its holder was killed")
    }
}

private const val INIT_PID = 1L
private const val WINDOWS_SYSTEM_PID = 4L
private const val NO_OFD_LOCKS = "skipped: only Linux has locks of an open file description"
private const val NO_PYTHON = "skipped: no python3 to hold a lock"
private const val SLEEP_MILLIS = 120L
private const val WAIT_TRIES = 200
private const val WAIT_STEP_MILLIS = 50L

/** A Node script that holds the OS lock kern contends with on Linux and macOS, `lockf(F_TLOCK)`, or on Windows. */
private fun nodeHolder(): String = if (hostOs == HostOs.Windows) NODE_HOLDER_WINDOWS else NODE_HOLDER

private const val NODE_HOLDER = """
    const ffi = process.getBuiltinModule('node:ffi'), fs = process.getBuiltinModule('fs');
    const libc = process.platform === 'darwin' ? 'libSystem.B.dylib' : 'libc.so.6';
    const c = ffi.dlopen(libc, { lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' } }).functions;
    const fd = fs.openSync(process.argv[1], 'r+');
    if (c.lockf(fd, 2, 0n) === 0) fs.writeFileSync(process.argv[2], 'held');
    setTimeout(() => {}, 30000);
"""

private const val NODE_HOLDER_WINDOWS = """
    $KERNEL32_LOCKS
    if (lockWholeFile(process.argv[1])) process.getBuiltinModule('fs').writeFileSync(process.argv[2], 'held');
    setTimeout(() => {}, 30000);
"""

private external interface ChildProcess : JsAny {
    val pid: Int

    fun kill(signal: String): Boolean
}

/** Starts [script] as a child of its own that takes the lock on [file], then writes [ready]; it ends by 30 s. */
private fun spawnNodeHolder(
    script: String,
    file: String,
    ready: String,
): ChildProcess = js(
    """process.getBuiltinModule('child_process')
        .spawn(process.execPath, ['-e', script, file, ready], { stdio: 'ignore', timeout: 30000 })""",
)

/** The Python process that `webTest/node/pythonLocks.mjs` started before the tests were loaded. */
private external interface PythonLocks : JsAny {
    /** Whether there is no `python3` here. */
    val isMissing: Boolean

    val pid: Int

    /** Lets go of the lock it holds, then "taken" once it holds the one on [file], or "busy" where it is refused. */
    @IgnorableReturnValue
    fun take(file: String): String

    /** Lets go of the lock it holds, if any. */
    fun free()
}

private val pythonLocks: PythonLocks by lazy { pythonLocks() }

private fun pythonLocks(): PythonLocks = js("globalThis.kernPythonLocks")
