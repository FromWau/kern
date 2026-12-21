@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// Windows marks a link to a folder when it is made; a trailing separator is how the target says it names one. With no
// type Node picks by what the target is now, which makes a file link to a folder not there yet.
@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also {
    val folder = target.endsWith('/') || target.endsWith('\\')
    nodeSymlink(target, toString(), if (folder) "dir" else null)
}

// Node reads the type on Windows alone.
private fun nodeSymlink(
    target: String,
    path: String,
    type: String?,
): Unit = js("process.getBuiltinModule('fs').symlinkSync(target, path, type)")

/** A new empty folder in the temp folder, made by Node itself rather than by the fs calls under test. */
internal fun nodeMakeTempFolder(): String =
    js("process.getBuiltinModule('fs').mkdtempSync(process.getBuiltinModule('os').tmpdir() + '/kern-fs-node-')")

internal fun nodeRemoveTree(path: String): Unit =
    js("process.getBuiltinModule('fs').rmSync(path, { recursive: true, force: true })")

/** "taken" or "busy", as a second Node process answers `lockf(F_TLOCK)` of [path], which it holds no lock on. */
internal fun lockfInAnotherProcess(path: String): String = spawnNode(LOCKF_ONCE, path)

private const val LOCKF_ONCE = """
    const ffi = process.getBuiltinModule('node:ffi'), fs = process.getBuiltinModule('fs');
    const libc = process.platform === 'darwin' ? 'libSystem.B.dylib' : 'libc.so.6';
    const c = ffi.dlopen(libc, { lockf: { arguments: ['int32', 'int32', 'int64'], return: 'int32' } }).functions;
    process.stdout.write(c.lockf(fs.openSync(process.argv[1], 'r+'), 2, 0n) === 0 ? 'taken' : 'busy');
"""

private fun spawnNode(
    script: String,
    argument: String,
): String = js(
    "process.getBuiltinModule('child_process')" +
        ".spawnSync(process.execPath, ['-e', script, argument], { encoding: 'utf8', timeout: 20000 }).stdout",
)

internal actual val underWasi: Boolean = false
