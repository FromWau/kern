package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

@InternalKernApi
public actual fun reportUncaught(e: Throwable) {
    e.printStackTrace()
}
