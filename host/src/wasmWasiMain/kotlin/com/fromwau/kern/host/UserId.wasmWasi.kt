package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// WASI has no users.
@InternalKernApi
public actual val effectiveUserId: Long? = null
