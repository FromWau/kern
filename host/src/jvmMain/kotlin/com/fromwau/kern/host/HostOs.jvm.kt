package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// One jar runs on any OS, so only the JVM asks at runtime.
@InternalKernApi
public actual val hostOs: HostOs = HostOs.of(System.getProperty("os.name"))
