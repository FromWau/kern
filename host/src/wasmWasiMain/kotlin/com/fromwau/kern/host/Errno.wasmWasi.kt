package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// No error numbers reach Kotlin here; a Node error names its errno in its code, which ofErrnoName reads.
@InternalKernApi
public actual fun Errno.valueHere(): Int? = null
