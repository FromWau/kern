package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/**
 * Reports [e] the way this platform reports an exception no code caught, without ending the process: on the JVM and
 * Android to the current thread's uncaught exception handler, falling back to the default one; natively to the app's
 * unhandled exception hook; printed to standard error without either, and elsewhere.
 */
@InternalKernApi
public expect fun reportUncaught(e: Throwable)
