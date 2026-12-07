package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/** The exit code a shell gives a process the signal numbered [signal] ended: 128 plus it. */
@InternalKernApi
public fun signalExitCode(signal: Int): Int = 128 + signal
