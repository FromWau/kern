package com.fromwau.kern.fs.test

import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory

// Linux's is empty and relative when neither TMPDIR nor TMP is set.
internal actual fun platformTempRoot(): Path = SystemTemporaryDirectory.takeIf { it.isAbsolute } ?: Path("/tmp")
