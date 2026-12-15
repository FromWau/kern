package com.fromwau.kern.fs

import android.os.Process
import com.fromwau.kern.path.Path

public actual fun currentProcessIdOrNull(): Long? = Process.myPid().toLong()

// Android has no ProcessHandle, and every live process has its folder under /proc.
internal actual fun isProcessRunning(pid: Long): Boolean = probePath(Path("/proc/$pid")) is PathProbe.Present
