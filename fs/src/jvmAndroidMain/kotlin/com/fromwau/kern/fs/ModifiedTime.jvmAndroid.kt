package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.FileTime
import kotlin.time.Instant

@InternalKernApi
public actual fun setLastModified(
    path: Path,
    time: Instant,
) {
    val file = Paths.get(path.toString())
    val stamp = java.time.Instant.ofEpochSecond(time.epochSeconds, time.nanosecondsOfSecond.toLong())
    Files.setLastModifiedTime(file, FileTime.from(stamp))
    // The JDK answers success where it stored another time, such as 1970 for 1601 on Linux.
    val kept = Files.getLastModifiedTime(file).toInstant()
    val keptAt = Instant.fromEpochSeconds(kept.epochSecond, kept.nano)
    if ((keptAt - time).absoluteValue >= COARSEST_TIME_STEP) {
        throw OsCallFailure(SystemCause.Other, path, "the file system kept $keptAt, not $time")
    }
}
