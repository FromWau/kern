@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// A browser does not tell; Node names the platform it runs on.
@InternalKernApi
public actual val hostOs: HostOs = if (isNode()) HostOs.ofNodePlatform(nodePlatform()) else HostOs.Other

private fun nodePlatform(): String = js("process.platform")
