package com.fromwau.kern.logger

internal actual class QueueLock {
    // A monitor, as only the VM gives a lock back whatever happens. On a full heap HotSpot can end a compiled method
    // without its finally blocks, where it has to make an object the JIT had left out. A lock of our own, which a
    // finally gives back, then stays taken, and every thread that logs waits for it for ever.
    // Nothing under it may block, as a virtual thread keeps its carrier while it holds a monitor on JDK 21 to 23.
    actual inline fun <T> withLock(block: () -> T): T = synchronized(this, block)
}

internal actual val mayEndHalfway: Boolean get() = true
