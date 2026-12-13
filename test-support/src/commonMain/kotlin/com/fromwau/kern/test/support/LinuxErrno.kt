package com.fromwau.kern.test.support

import com.fromwau.kern.host.Errno
import com.fromwau.kern.text.InternalKernApi

/** This error's Linux number, for a test that hands code the raw errno a Linux call would leave. */
@InternalKernApi
public val Errno.linuxNumber: Int
    get() = checkNotNull(linux) { "$name has no Linux number" }
