package com.fromwau.kern.logger

private var isClearingAsked = false

// Not cleared by whatever the logger runs next, as a flush inside onReport does its work in place: only the host's next
// microtask runs with nothing of this one left on the stack.
internal actual fun threadMarksToSet(): Array<Any?> {
    if (!isClearingAsked) {
        runSoon {
            isClearingAsked = false
            threadMarks().fill(null)
        }
        isClearingAsked = true
    }
    return threadMarks()
}
