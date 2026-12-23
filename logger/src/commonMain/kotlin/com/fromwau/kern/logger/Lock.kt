package com.fromwau.kern.logger

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * A reentrant lock that is given back whatever happens in between. On the JVM it is a monitor, which takes no call to
 * leave: a `ReentrantLock` stays taken for ever when the stack is too full for the call to its `unlock`, or when a full
 * heap has HotSpot end a compiled method without its `finally`.
 */
internal class Lock : SynchronizedObject()

internal inline fun <T> Lock.withLock(block: () -> T): T = synchronized(this, block)
