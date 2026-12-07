package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource = openPathSource(path, followLinks, streams)
