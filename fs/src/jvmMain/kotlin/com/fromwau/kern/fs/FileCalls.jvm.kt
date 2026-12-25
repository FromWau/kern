package com.fromwau.kern.fs

internal actual val fileCalls: FileCalls = PosixFileCalls { FfmFiles.calls().posix }
