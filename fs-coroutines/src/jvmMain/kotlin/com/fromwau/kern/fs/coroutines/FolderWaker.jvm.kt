package com.fromwau.kern.fs.coroutines

// A JDK that denies native access, or lacks a call, refuses the handles while they are made.
internal actual fun ffmInotifyCalls(): InotifyCalls? = try {
    FfmInotifyCalls()
} catch (_: Exception) {
    null
} catch (_: LinkageError) {
    null
}
