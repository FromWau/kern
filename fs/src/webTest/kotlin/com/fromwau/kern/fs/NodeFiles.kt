@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path

// On Windows Node's symlinkSync drops the trailing separator of an absolute target, so the link is made through kern's
// binding of CreateSymbolicLinkW, which stores the target it is handed. Windows marks a link to a folder when it is
// made; a trailing separator is how the target says it names one.
@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also {
    if (hostOs != HostOs.Windows) return@also nodeSymlink(target, toString())
    val folder = target.endsWith('/') || target.endsWith('\\')
    val code = nodeWindows.makeSymlink(windowsNameOf(this, nodeWindows), target.replace('/', '\\'), folder)
    check(code == 0) { "no link $this to $target: windows error $code" }
}

private fun nodeSymlink(
    target: String,
    path: String,
): Unit = js("process.getBuiltinModule('fs').symlinkSync(target, path)")

/** A new empty folder in the temp folder, made by Node itself rather than by the fs calls under test. */
internal fun nodeMakeTempFolder(): String =
    js("process.getBuiltinModule('fs').mkdtempSync(process.getBuiltinModule('os').tmpdir() + '/kern-fs-node-')")

// Windows closes a killed process's files a moment after the kill, and until then may refuse to remove them, so the
// removal is tried again for up to 7 s.
internal fun nodeRemoveTree(path: String): Unit = js(
    "process.getBuiltinModule('fs')" +
        ".rmSync(path, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 })",
)

/**
 * "taken" or "busy", as a second Node process that holds no lock on [path] answers the OS lock kern contends with
 * there: `lockf(F_TLOCK)` on Linux and macOS, and `LockFileEx` on the whole file on Windows.
 */
internal fun lockInAnotherProcess(path: String): String =
    spawnNode(if (hostOs == HostOs.Windows) LOCK_FILE_EX_ONCE else LOCKF_ONCE, path)

private const val LOCKF_ONCE = """
    const ffi = process.getBuiltinModule('node:ffi'), fs = process.getBuiltinModule('fs');
    const libc = process.platform === 'darwin' ? 'libSystem.B.dylib' : 'libc.so.6';
    const c = ffi.dlopen(libc, { lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' } }).functions;
    process.stdout.write(c.lockf(fs.openSync(process.argv[1], 'r+'), 2, 0n) === 0 ? 'taken' : 'busy');
"""

/**
 * A Node script for a child process on Windows that defines `lockWholeFile(path)`, which opens the file at `path` for
 * reading and writing and takes `LockFileEx` on the whole file, exclusive and without waiting; true once it holds it.
 */
internal const val KERNEL32_LOCKS = """
    const k = process.getBuiltinModule('node:ffi').dlopen('kernel32.dll', {
        CreateFileW: { arguments: ['buffer', 'uint32', 'uint32', 'pointer', 'uint32', 'uint32', 'pointer'],
            return: 'pointer' },
        LockFileEx: { arguments: ['pointer', 'uint32', 'uint32', 'uint32', 'uint32', 'buffer'], return: 'int32' },
    }).functions;
    const lockWholeFile = (path) => {
        const handle = k.CreateFileW(Buffer.from(path + '\0', 'utf16le'), 0xC0000000, 7, null, 3, 0, null);
        if (handle === 0xFFFFFFFFFFFFFFFFn) throw new Error('could not open ' + path);
        return k.LockFileEx(handle, 3, 0, 0xFFFFFFFF, 0xFFFFFFFF, Buffer.alloc(32)) !== 0;
    };
"""

// Its own CreateFileW and LockFileEx, so kern's NtLockFile through Node's descriptor is checked against the call
// Windows documents for it.
private const val LOCK_FILE_EX_ONCE = """
    $KERNEL32_LOCKS
    process.stdout.write(lockWholeFile(process.argv[1]) ? 'taken' : 'busy');
"""

private fun spawnNode(
    script: String,
    argument: String,
): String = js(
    "process.getBuiltinModule('child_process')" +
        ".spawnSync(process.execPath, ['-e', script, argument], { encoding: 'utf8', timeout: 20000 }).stdout",
)

internal actual val underWasi: Boolean = false

internal actual val readsAccess: Boolean = false
