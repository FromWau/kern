package com.fromwau.kern.fs

import android.os.Process
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

public actual fun currentProcessIdOrNull(): Long? = Process.myPid().toLong()

// Android has no ProcessHandle, and every live process has its folder under /proc.
internal actual fun isProcessRunning(pid: Long): Boolean = SystemFileSystem.exists(Path("/proc/$pid"))
