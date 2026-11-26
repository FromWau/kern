package com.fromwau.kern.dirs

import platform.Foundation.NSHomeDirectory

internal actual fun platformAccountHome(): String? = NSHomeDirectory().asRoot()
