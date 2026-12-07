@file:OptIn(ExperimentalNativeApi::class)

package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.getUnhandledExceptionHook

@InternalKernApi
public actual fun reportUncaught(e: Throwable) {
    val hook = getUnhandledExceptionHook()
    if (hook != null) hook(e) else e.printStackTrace()
}
