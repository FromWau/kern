package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource = FfmFiles.here?.openSource(path, followLinks, streams) ?: openPathSource(path, followLinks, streams)
