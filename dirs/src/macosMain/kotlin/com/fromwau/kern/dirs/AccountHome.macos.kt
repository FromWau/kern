package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import platform.Foundation.NSHomeDirectory

internal actual fun platformAccountHome(): Path? = Path(NSHomeDirectory()).asRoot()
