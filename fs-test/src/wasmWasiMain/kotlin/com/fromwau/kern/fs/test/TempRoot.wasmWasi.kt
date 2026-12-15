package com.fromwau.kern.fs.test

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import kotlinx.io.files.SystemTemporaryDirectory

internal actual fun systemTempRoot(): Path = SystemTemporaryDirectory.toKernPath()
