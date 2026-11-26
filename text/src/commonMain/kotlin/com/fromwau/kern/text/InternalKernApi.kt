package com.fromwau.kern.text

/** Marks what kern's own modules share so their rules cannot drift apart; it may change in any release. */
@RequiresOptIn(
    message = "For kern's own modules; it may change in any release.",
    level = RequiresOptIn.Level.WARNING,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
public annotation class InternalKernApi
