@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// Node has process.geteuid on POSIX only, not on Windows or Android; a browser has no process at all.
@InternalKernApi
public actual val effectiveUserId: Long? get() = if (isNode() && hasGeteuid()) nodeGeteuid().toLong() else null

private fun hasGeteuid(): Boolean = js("typeof process.geteuid === 'function'")

private fun nodeGeteuid(): Double = js("process.geteuid()")
