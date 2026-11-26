package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/** Whether this JavaScript runs on Node, which has a process, its environment and its standard streams. */
@InternalKernApi
public fun isNode(): Boolean =
    js("typeof process !== 'undefined' && process.versions != null && typeof process.versions.node === 'string'")
