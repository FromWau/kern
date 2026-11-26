package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// A browser does not tell; Node names the platform it runs on.
@InternalKernApi
public actual val hostOs: HostOs = if (isNode()) nodeOs(nodePlatform()) else HostOs.Other

private fun nodeOs(platform: String): HostOs = when (platform) {
    "linux" -> HostOs.Linux
    "darwin" -> HostOs.MacOs
    "win32" -> HostOs.Windows
    "android" -> HostOs.Android
    else -> HostOs.Other
}

private fun nodePlatform(): String = js("process.platform")
