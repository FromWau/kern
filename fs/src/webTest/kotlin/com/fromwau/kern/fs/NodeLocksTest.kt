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
    private var holder: JsAny? = null

    @AfterTest
    fun cleanUp() {
        holder?.let(::killHolder)
        nodeRemoveTree(dir.toString())
    }

    @Test
    fun `a lock held by another Node process is LockBusy until that process is killed`() {
        lockFile.tryLock().assertSuccess().close()
        holder = startHolder(NODE_HOLDER, lockFile, ready)
        waitForReady()

        assertEquals(Err(FileError.LockBusy(lockFile, holderPid = null, waited = Duration.ZERO)), lockFile.tryLock())

        killHolder(checkNotNull(holder))
        lockFile.tryLockAfterHolderEnds().close()
    }

    @Test
    fun `a lock held by a Python fcntl process is LockBusy`() {
        if (!pythonAvailable()) return println(NO_PYTHON)
        lockFile.tryLock().assertSuccess().close()
        holder = startHolder(PYTHON_HOLDER, lockFile, ready)
        waitForReady()

        assertEquals(Err(FileError.LockBusy(lockFile, holderPid = null, waited = Duration.ZERO)), lockFile.tryLock())
    }

    @Test
    fun `a lock held here keeps a Python fcntl lock out until it is released`() {
        if (!pythonAvailable()) return println(NO_PYTHON)
        val lock = lockFile.tryLock().assertSuccess()

        assertEquals("busy", pythonLocks(lockFile))

        lock.close()
        assertEquals("taken", pythonLocks(lockFile))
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

        assertEquals("busy", lockfInAnotherProcess(lockFile.toString()))
        lock.close()
        assertEquals("taken", lockfInAnotherProcess(lockFile.toString()))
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
private const val NO_PYTHON = "skipped: no python3 to hold an fcntl lock"
private const val SLEEP_MILLIS = 120L
private const val WAIT_TRIES = 200
private const val WAIT_STEP_MILLIS = 50L

private const val NODE_HOLDER = """
    const ffi = process.getBuiltinModule('node:ffi'), fs = process.getBuiltinModule('fs');
    const libc = process.platform === 'darwin' ? 'libSystem.B.dylib' : 'libc.so.6';
    const c = ffi.dlopen(libc, { lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' } }).functions;
    const fd = fs.openSync(process.argv[1], 'r+');
    if (c.lockf(fd, 2, 0n) === 0) fs.writeFileSync(process.argv[2], 'held');
    setTimeout(() => {}, 30000);
"""

private const val PYTHON_HOLDER = """
import fcntl, sys, time
f = open(sys.argv[1], 'r+')
fcntl.lockf(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
open(sys.argv[2], 'w').write('held')
time.sleep(30)
"""

private const val PYTHON_ONCE = """
import fcntl, sys
f = open(sys.argv[1], 'r+')
try:
    fcntl.lockf(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
    print('taken', end='')
except OSError:
    print('busy', end='')
"""

/** Starts [script] as a child of its own that holds a lock on [file], then writes [ready]; it ends by itself after 30 s. */
private fun startHolder(
    script: String,
    file: Path,
    ready: Path,
): JsAny = spawnHolder(script, script === PYTHON_HOLDER, file.toString(), ready.toString())

private fun spawnHolder(
    script: String,
    python: Boolean,
    file: String,
    ready: String,
): JsAny = js(
    """(() => {
        const command = python ? 'python3' : process.execPath;
        const flag = python ? '-c' : '-e';
        return process.getBuiltinModule('child_process')
            .spawn(command, [flag, script, file, ready], { stdio: 'ignore', timeout: 30000 });
    })()""",
)

private fun killHolder(child: JsAny): Unit = js("child.kill('SIGKILL')")

private fun pythonAvailable(): Boolean = js(
    "process.getBuiltinModule('child_process').spawnSync('python3', ['--version'], { timeout: 20000 }).status === 0",
)

/** "taken" or "busy", as a Python process answers `fcntl.lockf` of [file]. */
private fun pythonLocks(file: Path): String = runPython(PYTHON_ONCE, file.toString())

private fun runPython(
    script: String,
    file: String,
): String = js(
    """process.getBuiltinModule('child_process')
        .spawnSync('python3', ['-c', script, file], { encoding: 'utf8', timeout: 20000 }).stdout""",
)
