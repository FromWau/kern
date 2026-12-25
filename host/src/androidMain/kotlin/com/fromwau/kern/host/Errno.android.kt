package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// A Linux kernel: the numbers Errno holds.
@InternalKernApi
public actual fun Errno.valueHere(): Int? = linux
