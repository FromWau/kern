package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.time.Instant

internal actual fun writeLastModified(
    path: Path,
    time: Instant,
) {
    val file = path.toNio()
    val stamp = java.time.Instant.ofEpochSecond(time.epochSeconds, time.nanosecondsOfSecond.toLong())
    Files.setLastModifiedTime(file, FileTime.from(stamp))
}

internal actual val changedAtIsChangeTime: Boolean = true
