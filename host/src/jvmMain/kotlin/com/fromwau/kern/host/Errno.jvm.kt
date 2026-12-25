package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

@InternalKernApi
public actual fun Errno.valueHere(): Int? = valueOn(hostOs)

// kern calls no C library on the JVM on Windows, so Linux's numbers stand there for the errors kern makes itself.
internal fun Errno.valueOn(os: HostOs): Int? = if (os is HostOs.Apple) apple else linux
