package com.fromwau.kern.crash.screen

import com.fromwau.kern.path.Path
import java.io.File
import java.nio.file.Files

/** A new empty folder, made by Java: `fs-test`, which makes them elsewhere in kern, has no files on Windows here. */
internal fun scratchFolder(): File = Files.createTempDirectory("kern-crash-screen").toFile()

internal fun File.toKernPath(): Path = Path(path)
