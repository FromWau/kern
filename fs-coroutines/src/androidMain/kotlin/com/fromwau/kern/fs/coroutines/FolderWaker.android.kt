package com.fromwau.kern.fs.coroutines

// Android has no foreign function API, so its watches go through the WatchService.
internal actual fun ffmInotifyCalls(): InotifyCalls? = null
