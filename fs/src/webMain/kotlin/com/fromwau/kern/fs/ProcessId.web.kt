@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.isNode

public actual fun currentProcessIdOrNull(): Long? = if (isNode()) nodeProcessId().toLong() else null

// Signal 0 checks without sending; EPERM means a process is there that this user may not signal.
internal actual fun isProcessRunning(pid: Long): Boolean {
    if (!isNode() || pid > Int.MAX_VALUE) return false
    return signalZeroFailure(pid.toInt()).let { it == null || it == "EPERM" }
}

private fun nodeProcessId(): Int = js("process.pid")

private fun signalZeroFailure(pid: Int): String? =
    js("(() => { try { process.kill(pid, 0); return null } catch (e) { return String(e.code) } })()")
