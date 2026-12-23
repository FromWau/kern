package com.fromwau.kern.env

// Android has /proc, and its runtime has no foreign function API.
internal actual val foreignGetcwd: Getcwd? = null
