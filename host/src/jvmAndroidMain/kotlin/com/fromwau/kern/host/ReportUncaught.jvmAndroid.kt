package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// Android types the thread's handler nullable, so without one this falls back the way a JVM thread group does.
@InternalKernApi
public actual fun reportUncaught(e: Throwable) {
    val thread = Thread.currentThread()
    val handler = thread.uncaughtExceptionHandler ?: Thread.getDefaultUncaughtExceptionHandler()
    if (handler != null) handler.uncaughtException(thread, e) else e.printStackTrace()
}
