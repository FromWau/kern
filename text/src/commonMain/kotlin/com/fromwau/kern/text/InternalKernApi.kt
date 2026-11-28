package com.fromwau.kern.text

/** Marks what kern's own modules use from one another; it may change in any release. */
@RequiresOptIn(
    message = "For kern's own modules; it may change in any release.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
public annotation class InternalKernApi
