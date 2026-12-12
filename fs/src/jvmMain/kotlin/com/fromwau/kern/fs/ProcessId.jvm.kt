package com.fromwau.kern.fs

public actual fun currentProcessIdOrNull(): Long? = ProcessHandle.current().pid()

internal actual fun isProcessRunning(pid: Long): Boolean = ProcessHandle.of(pid).isPresent
