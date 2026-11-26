package com.fromwau.kern.dirs

// Windows native reads the home from USERPROFILE, a variable, so there is no account home apart from the environment.
internal actual fun platformAccountHome(): String? = null
