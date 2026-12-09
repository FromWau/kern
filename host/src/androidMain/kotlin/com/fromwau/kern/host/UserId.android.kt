package com.fromwau.kern.host

import android.system.Os
import com.fromwau.kern.text.InternalKernApi

// Os.geteuid answers the uid_t's bits as a signed Int.
@InternalKernApi
public actual val effectiveUserId: Long? get() = Os.geteuid().toUInt().toLong()
