package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource = TODO("Node: Task 2")

internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink = TODO("Node: Task 2")

internal actual fun checkWritable(path: Path): Unit = TODO("Node: Task 4")

internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile = TODO("Node: Task 4")
