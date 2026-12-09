package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// Windows names a user by a SID, which has no number to answer with.
@InternalKernApi
public actual val effectiveUserId: Long? = null
