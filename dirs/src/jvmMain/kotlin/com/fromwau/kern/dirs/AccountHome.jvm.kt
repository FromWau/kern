package com.fromwau.kern.dirs

internal actual fun platformAccountHome(): String? = System.getProperty("user.home")?.asRoot()
