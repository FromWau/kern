package com.fromwau.kern.dirs

// No home of the account's own here: an app's folders come from the platform, not from a user's home.
internal actual fun platformAccountHome(): String? = null
