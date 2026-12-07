package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/**
 * Whether this JVM refuses kern native access: runs [load], which makes the first foreign function API calls, and
 * answers true when it was refused. Any other throw from [load] reaches the caller.
 */
@InternalKernApi
public fun nativeAccessRefused(load: () -> Unit): Boolean = try {
    load()
    false
} catch (_: IllegalCallerException) {
    true
} catch (failure: ExceptionInInitializerError) {
    // The refusal thrown while a holder of the calls initialises arrives wrapped.
    if (failure.cause is IllegalCallerException) true else throw failure
}
