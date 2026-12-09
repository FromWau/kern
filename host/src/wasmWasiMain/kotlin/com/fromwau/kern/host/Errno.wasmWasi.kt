package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// A WASI preview1 host: the numbers Errno holds for it.
@InternalKernApi
public actual fun Errno.valueHere(): Int? = wasi
