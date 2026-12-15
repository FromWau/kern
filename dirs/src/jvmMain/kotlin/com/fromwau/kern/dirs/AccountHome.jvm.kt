package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path

internal actual fun platformAccountHome(): Path? = System.getProperty("user.home")?.let(::Path)?.asRoot()
