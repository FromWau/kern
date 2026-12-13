@file:OptIn(ExperimentalWasmInterop::class)

package com.fromwau.kern.fs

import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.WasmImport

// Each answers its errno, 0 for success; a pointer is an address in this module's memory, a string a pointer and a
// length, and a result is written through the last pointer.

@WasmImport("wasi_snapshot_preview1", "fd_prestat_get")
internal external fun fdPrestatGet(
    fd: Int,
    prestat: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "fd_prestat_dir_name")
internal external fun fdPrestatDirName(
    fd: Int,
    name: Int,
    nameLength: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_open")
internal external fun pathOpen(
    fd: Int,
    lookupFlags: Int,
    path: Int,
    pathLength: Int,
    openFlags: Int,
    rightsBase: Long,
    rightsInheriting: Long,
    fdFlags: Int,
    opened: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "fd_close")
internal external fun fdClose(fd: Int): Int

@WasmImport("wasi_snapshot_preview1", "fd_read")
internal external fun fdRead(
    fd: Int,
    iovecs: Int,
    iovecCount: Int,
    read: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "fd_write")
internal external fun fdWrite(
    fd: Int,
    ciovecs: Int,
    ciovecCount: Int,
    written: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "fd_seek")
internal external fun fdSeek(
    fd: Int,
    offset: Long,
    whence: Int,
    newOffset: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "fd_sync")
internal external fun fdSync(fd: Int): Int

@WasmImport("wasi_snapshot_preview1", "fd_filestat_get")
internal external fun fdFilestatGet(
    fd: Int,
    filestat: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "fd_filestat_set_size")
internal external fun fdFilestatSetSize(
    fd: Int,
    size: Long,
): Int

@WasmImport("wasi_snapshot_preview1", "fd_filestat_set_times")
internal external fun fdFilestatSetTimes(
    fd: Int,
    accessed: Long,
    modified: Long,
    fstFlags: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "fd_readdir")
internal external fun fdReaddir(
    fd: Int,
    buffer: Int,
    bufferLength: Int,
    cookie: Long,
    used: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_filestat_get")
internal external fun pathFilestatGet(
    fd: Int,
    lookupFlags: Int,
    path: Int,
    pathLength: Int,
    filestat: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_filestat_set_times")
internal external fun pathFilestatSetTimes(
    fd: Int,
    lookupFlags: Int,
    path: Int,
    pathLength: Int,
    accessed: Long,
    modified: Long,
    fstFlags: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_create_directory")
internal external fun pathCreateDirectory(
    fd: Int,
    path: Int,
    pathLength: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_remove_directory")
internal external fun pathRemoveDirectory(
    fd: Int,
    path: Int,
    pathLength: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_unlink_file")
internal external fun pathUnlinkFile(
    fd: Int,
    path: Int,
    pathLength: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_rename")
internal external fun pathRename(
    fd: Int,
    oldPath: Int,
    oldPathLength: Int,
    newFd: Int,
    newPath: Int,
    newPathLength: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_link")
internal external fun pathLink(
    oldFd: Int,
    oldLookupFlags: Int,
    oldPath: Int,
    oldPathLength: Int,
    newFd: Int,
    newPath: Int,
    newPathLength: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_symlink")
internal external fun pathSymlink(
    target: Int,
    targetLength: Int,
    fd: Int,
    path: Int,
    pathLength: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "path_readlink")
internal external fun pathReadlink(
    fd: Int,
    path: Int,
    pathLength: Int,
    buffer: Int,
    bufferLength: Int,
    used: Int,
): Int

@WasmImport("wasi_snapshot_preview1", "poll_oneoff")
internal external fun pollOneoff(
    subscriptions: Int,
    events: Int,
    subscriptionCount: Int,
    eventCount: Int,
): Int
