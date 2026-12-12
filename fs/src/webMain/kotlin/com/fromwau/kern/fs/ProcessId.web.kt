package com.fromwau.kern.fs

import com.fromwau.kern.host.isNode

public actual fun currentProcessIdOrNull(): Long? = if (isNode()) TODO("Node: Task 5") else null

internal actual fun isProcessRunning(pid: Long): Boolean = TODO("Node: Task 5")
