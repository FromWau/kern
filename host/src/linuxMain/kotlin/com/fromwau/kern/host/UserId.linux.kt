package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi
import platform.posix.geteuid

@InternalKernApi
public actual val effectiveUserId: Long? get() = geteuid().toLong()
